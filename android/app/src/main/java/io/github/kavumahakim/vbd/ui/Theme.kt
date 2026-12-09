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
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils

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

/**
 * An accent made from a hue (0-360) and saturation (0-1). The lightness of
 * each tone is fixed, so text on every role stays readable whatever is picked.
 */
fun accentFromHue(name: String, hue: Float, saturation: Float): Accent {
    val h = hue.coerceIn(0f, 359.9f)
    val s = saturation.coerceIn(0f, 1f)
    fun t(l: Float) = Color.hsl(h, s, l)
    return Accent(
        name,
        light = listOf(t(0.38f), Color.White, t(0.90f), t(0.12f)),
        dark = listOf(t(0.78f), t(0.18f), t(0.30f), t(0.90f)),
    )
}

/** The accent colours Settings offers, besides following the wallpaper and "custom". */
val Accents: Map<String, Accent> = linkedMapOf(
    "blue" to Accent("Blue", tones(0xFF415F91, 0xFFFFFFFF, 0xFFD6E3FF, 0xFF001B3E),
        tones(0xFFAAC7FF, 0xFF0A305F, 0xFF284777, 0xFFD6E3FF)),
    "indigo" to accentFromHue("Indigo", 238f, 0.42f),
    "purple" to Accent("Purple", tones(0xFF6750A4, 0xFFFFFFFF, 0xFFEADDFF, 0xFF21005D),
        tones(0xFFD0BCFF, 0xFF381E72, 0xFF4F378B, 0xFFEADDFF)),
    "pink" to Accent("Pink", tones(0xFF8E4957, 0xFFFFFFFF, 0xFFFFD9DE, 0xFF3B0716),
        tones(0xFFFFB2BE, 0xFF561D2A, 0xFF72333F, 0xFFFFD9DE)),
    "red" to Accent("Red", tones(0xFF8F4C38, 0xFFFFFFFF, 0xFFFFDBD1, 0xFF3A0B01),
        tones(0xFFFFB5A0, 0xFF561F0F, 0xFF723523, 0xFFFFDBD1)),
    "orange" to Accent("Orange", tones(0xFF8B5000, 0xFFFFFFFF, 0xFFFFDCBE, 0xFF2C1600),
        tones(0xFFFFB870, 0xFF4A2800, 0xFF693C00, 0xFFFFDCBE)),
    "amber" to accentFromHue("Amber", 44f, 0.85f),
    "green" to Accent("Green", tones(0xFF4C662B, 0xFFFFFFFF, 0xFFCDEDA3, 0xFF102000),
        tones(0xFFB1D18A, 0xFF1F3701, 0xFF354E16, 0xFFCDEDA3)),
    "teal" to Accent("Teal", tones(0xFF006A6A, 0xFFFFFFFF, 0xFF9CF1F0, 0xFF002020),
        tones(0xFF80D5D4, 0xFF003737, 0xFF004F4F, 0xFF9CF1F0)),
    "mono" to accentFromHue("Mono", 0f, 0f),
)

/** True where the phone can lend its wallpaper colours (Android 12+). */
val wallpaperColorsAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

private fun ColorScheme.withAccent(a: Accent, dark: Boolean): ColorScheme {
    val (p, onP, pc, onPc) = if (dark) a.dark else a.light
    // The navigation bar and chips use the secondary container: tint it to match.
    return copy(primary = p, onPrimary = onP, primaryContainer = pc, onPrimaryContainer = onPc,
        secondaryContainer = pc, onSecondaryContainer = onPc, surfaceTint = p, inversePrimary = if (dark) a.light[0] else a.dark[0])
}

/** Backgrounds and cards take a faint shade of the primary colour's hue. */
private fun ColorScheme.tinted(dark: Boolean): ColorScheme {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(primary.toArgb(), hsl)
    val h = hsl[0]
    val s = (hsl[1] * 0.5f).coerceAtMost(0.32f)
    fun t(l: Float) = Color.hsl(h, s, l)
    return if (dark) copy(
        background = t(0.08f), surface = t(0.08f), surfaceVariant = t(0.24f),
        surfaceContainerLowest = t(0.05f), surfaceContainerLow = t(0.10f), surfaceContainer = t(0.12f),
        surfaceContainerHigh = t(0.16f), surfaceContainerHighest = t(0.20f),
    ) else copy(
        background = t(0.97f), surface = t(0.97f), surfaceVariant = t(0.88f),
        surfaceContainerLowest = Color.White, surfaceContainerLow = t(0.95f), surfaceContainer = t(0.93f),
        surfaceContainerHigh = t(0.91f), surfaceContainerHighest = t(0.89f),
    )
}

private fun ColorScheme.pureBlack(): ColorScheme = copy(
    background = Color.Black, surface = Color.Black,
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0A0A0C),
    surfaceContainer = Color(0xFF111114), surfaceContainerHigh = Color(0xFF1A1A1E),
    surfaceContainerHighest = Color(0xFF242428),
)

/** Every colour role eases to its new value, so a theme change fades in rather than snapping. */
@Composable
private fun animated(target: ColorScheme, durationMs: Int): ColorScheme {
    @Composable
    fun a(c: Color) = animateColorAsState(c, tween(durationMs), label = "theme").value
    return target.copy(
        primary = a(target.primary), onPrimary = a(target.onPrimary),
        primaryContainer = a(target.primaryContainer), onPrimaryContainer = a(target.onPrimaryContainer),
        inversePrimary = a(target.inversePrimary),
        secondary = a(target.secondary), onSecondary = a(target.onSecondary),
        secondaryContainer = a(target.secondaryContainer), onSecondaryContainer = a(target.onSecondaryContainer),
        tertiary = a(target.tertiary), onTertiary = a(target.onTertiary),
        tertiaryContainer = a(target.tertiaryContainer), onTertiaryContainer = a(target.onTertiaryContainer),
        background = a(target.background), onBackground = a(target.onBackground),
        surface = a(target.surface), onSurface = a(target.onSurface),
        surfaceVariant = a(target.surfaceVariant), onSurfaceVariant = a(target.onSurfaceVariant),
        surfaceTint = a(target.surfaceTint),
        inverseSurface = a(target.inverseSurface), inverseOnSurface = a(target.inverseOnSurface),
        outline = a(target.outline), outlineVariant = a(target.outlineVariant),
        surfaceBright = a(target.surfaceBright), surfaceDim = a(target.surfaceDim),
        surfaceContainerLowest = a(target.surfaceContainerLowest), surfaceContainerLow = a(target.surfaceContainerLow),
        surfaceContainer = a(target.surfaceContainer), surfaceContainerHigh = a(target.surfaceContainerHigh),
        surfaceContainerHighest = a(target.surfaceContainerHighest),
    )
}

@Composable
fun VbdTheme(content: @Composable () -> Unit) {
    val settings by SettingsStore.state.collectAsState()
    val dark = when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val accent = if (settings.accent == "custom") accentFromHue("Custom", settings.customHue, settings.customSaturation)
        else Accents[settings.accent]
    var scheme = when {
        // Android 12+ can take its colours from the wallpaper, like the rest of the phone.
        accent == null && wallpaperColorsAvailable ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkFallback
        else -> LightFallback
    }
    if (accent != null) scheme = scheme.withAccent(accent, dark)
    if (settings.tintedSurfaces) scheme = scheme.tinted(dark)
    if (dark && settings.pureBlack) scheme = scheme.pureBlack()
    val duration = if (settings.transitions == "off") 0 else 450
    MaterialTheme(colorScheme = animated(scheme, duration), shapes = RoundShapes, content = content)
}

private val Rainbow = listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f).map { Color.hsl(it.coerceAtMost(359.9f), 0.85f, 0.55f) }

/** A row of colour swatches; the chosen one carries a tick. "Custom" opens a colour mixer. */
@Composable
fun AccentPicker(
    selected: String,
    customHue: Float,
    customSaturation: Float,
    onSelect: (String) -> Unit,
    onCustom: (hue: Float, saturation: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val custom = accentFromHue("Custom", customHue, customSaturation)
    val choices = buildList {
        if (wallpaperColorsAvailable) add(Triple("wallpaper", "Wallpaper", null as Color?))
        Accents.forEach { (key, a) -> add(Triple(key, a.name, if (dark) a.dark[0] else a.light[0])) }
        add(Triple("custom", "Custom", if (dark) custom.dark[0] else custom.light[0]))
    }
    var mixing by remember { mutableStateOf(false) }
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
                        .clickable {
                            onSelect(key)
                            if (key == "custom") mixing = true
                        }
                        .semantics { contentDescription = "$label colour" + if (chosen) ", selected" else "" },
                    contentAlignment = Alignment.Center,
                ) {
                    val tint = if (color == null || color.luminance() < 0.5f) Color.White else Color.Black
                    when {
                        chosen -> Icon(Icons.Rounded.Check, null, tint = tint)
                        key == "custom" -> Icon(Icons.Rounded.Colorize, null, tint = tint)
                    }
                }
                Text(label, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
    if (mixing) {
        ColorMixer(customHue, customSaturation, onDone = { h, s -> onCustom(h, s); mixing = false },
            onDismiss = { mixing = false })
    }
}

/** Pick a hue and how strong it is; the swatches show the colour as the app will use it. */
@Composable
private fun ColorMixer(hue: Float, saturation: Float, onDone: (Float, Float) -> Unit, onDismiss: () -> Unit) {
    var h by remember { mutableFloatStateOf(hue) }
    var s by remember { mutableFloatStateOf(saturation) }
    val preview = accentFromHue("Custom", h, s)
    val clear = SliderDefaults.colors(activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent,
        activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom colour") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (preview.light + preview.dark).distinct().forEach {
                        Box(Modifier.size(32.dp).clip(CircleShape).background(it)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("Colour", style = MaterialTheme.typography.labelLarge)
                Box(contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(Brush.horizontalGradient(Rainbow)))
                    Slider(h, { h = it }, valueRange = 0f..360f, colors = clear,
                        modifier = Modifier.semantics { contentDescription = "Hue" })
                }
                Text("Strength", style = MaterialTheme.typography.labelLarge)
                Box(contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape)
                        .background(Brush.horizontalGradient(listOf(Color.hsl(h.coerceAtMost(359.9f), 0f, 0.5f),
                            Color.hsl(h.coerceAtMost(359.9f), 1f, 0.5f)))))
                    Slider(s, { s = it }, valueRange = 0f..1f, colors = clear,
                        modifier = Modifier.semantics { contentDescription = "Strength" })
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(h, s) }) { Text("Use colour") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
