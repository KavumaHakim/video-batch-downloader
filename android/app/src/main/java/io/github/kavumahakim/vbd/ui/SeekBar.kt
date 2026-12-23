package io.github.kavumahakim.vbd.ui

import android.provider.Settings.Global
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.github.kavumahakim.vbd.Settings
import io.github.kavumahakim.vbd.SettingsStore
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** The seek bar's looks, as stored in [Settings.seekStyle]. */
val SEEK_STYLES = listOf("line" to "Line", "wave" to "Wave", "bars" to "Bars", "beads" to "Beads", "liquid" to "Liquid", "comet" to "Comet")
val SEEK_COLORS = listOf("theme" to "Theme", "cover" to "Album cover", "blend" to "Blend", "rainbow" to "Rainbow")
val SEEK_MOTIONS = listOf("off" to "Still", "calm" to "Calm", "lively" to "Lively")

private const val TAU = (2 * PI).toFloat()

/** Everything a style draws from; [time] is in seconds and stands still while paused. */
internal class SeekFrame(
    val at: Float, val time: Float,
    /** 1 while playing, easing to 0 on pause so the bar comes to rest. */
    val life: Float,
    /** 1 while a finger holds the bar. */
    val held: Float,
    val scale: Float, val colors: List<Color>, val rest: Color, val shape: FloatArray,
) {
    fun colorAt(t: Float): Color {
        if (colors.size == 1) return colors[0]
        val p = t.coerceIn(0f, 1f) * (colors.size - 1)
        val i = p.toInt().coerceAtMost(colors.size - 2)
        return lerp(colors[i], colors[i + 1], p - i)
    }
}

/** Made-up bar heights, always the same for the same song. Decoration, not the song's real sound. */
internal fun barShape(seed: String): FloatArray {
    val r = Random(seed.hashCode())
    val a = r.nextFloat() * TAU
    return FloatArray(97) { i -> (0.2f + 0.45f * r.nextFloat() + 0.35f * abs(sin(i * 0.21f + a))).coerceAtMost(1f) }
}

@Composable
private fun seekColors(name: String, artwork: String, dark: Boolean, onDark: Boolean): List<Color> {
    val scheme = MaterialTheme.colorScheme
    val hue = if (name == "cover") coverHue(artwork) else null
    val light = if (dark) 0.72f else 0.42f
    return when {
        name == "rainbow" -> remember(light) { (0..6).map { Color.hsl(it * 50f, 0.8f, light) } }
        name == "blend" -> listOf(scheme.primary, scheme.tertiary)
            .map { if (onDark) lerp(it, Color.White, 0.45f) else it }
        hue != null -> listOf(Color.hsl(hue[0], hue[1].coerceAtMost(0.85f), light))
        onDark -> listOf(Color.White)
        else -> listOf(scheme.primary)
    }
}

/** Seconds of movement so far, counted only while [running]; read it when drawing, not composing. */
@Composable
private fun motionTime(running: Boolean, speed: Float): State<Float> {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running, speed) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            time.floatValue += (now - last) / 1e9f * speed
            last = now
        }
    }
    return time
}

/** Draws the bar in the chosen look. [at] is read while drawing, so progress costs no recomposition. */
@Composable
private fun SeekTrack(
    look: Settings, style: String, playing: Boolean, held: Boolean, seed: String, artwork: String,
    onDark: Boolean, modifier: Modifier = Modifier, at: () -> Float,
) {
    val context = LocalContext.current
    // Someone who turned animations off for the whole phone means here too.
    val allowed = remember { Global.getFloat(context.contentResolver, Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
    val moving = allowed && look.seekMotion != "off"
    val time = motionTime(playing && moving, if (look.seekMotion == "calm") 0.45f else 1f)
    val life = animateFloatAsState(if (playing || !moving) 1f else 0f, tween(600), label = "life")
    val grip = animateFloatAsState(if (held) 1f else 0f, spring(Spring.DampingRatioMediumBouncy), label = "held")
    val dark = onDark || MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val colors = seekColors(look.seekColor, artwork, dark, onDark)
    val rest = (if (onDark) Color.White else MaterialTheme.colorScheme.onSurface).copy(alpha = if (onDark) 0.3f else 0.2f)
    val shape = remember(seed) { barShape(seed) }
    Canvas(modifier.fillMaxWidth().height(40.dp)) {
        val frame = SeekFrame(at().coerceIn(0f, 1f), time.value, life.value, grip.value, look.seekSize, colors, rest, shape)
        val mirrored = layoutDirection == LayoutDirection.Rtl
        withTransform({ if (mirrored) scale(-1f, 1f) }) { drawSeek(style, frame) }
    }
}

internal fun DrawScope.drawSeek(style: String, f: SeekFrame) {
    val dp = density * f.scale
    val x = f.at * size.width
    val mid = size.height / 2
    val brush = if (f.colors.size == 1) SolidColor(f.colors[0]) else Brush.horizontalGradient(f.colors, 0f, size.width)
    val head = f.colorAt(f.at)
    fun line(from: Float, to: Float, width: Float, paint: Brush) {
        if (to > from) drawLine(paint, Offset(from, mid), Offset(to, mid), width, StrokeCap.Round)
    }
    when (style) {
        // A ripple runs along what has played, and lies flat when the music stops.
        "wave" -> {
            val length = 30 * dp
            line(x + 8 * dp, size.width, 4 * dp, SolidColor(f.rest))
            val path = Path()
            var px = 0f
            while (px <= x) {
                val ease = minOf(1f, px / length, (x - px) / length)
                val y = mid + sin(px / length * TAU - f.time * 5) * 5 * dp * f.life * ease
                if (px == 0f) path.moveTo(px, y) else path.lineTo(px, y)
                px += 2 * density
            }
            drawPath(path, brush, style = Stroke(4 * dp, cap = StrokeCap.Round))
            val tall = (20 + 8 * f.held) * dp
            drawRoundRect(head, Offset(x - 2.5f * dp, mid - tall / 2), Size(5 * dp, tall), CornerRadius(2.5f * dp))
        }
        // Bars dance once played, and rise under the finger.
        "bars" -> {
            val step = 6 * dp
            val count = (size.width / step).toInt().coerceAtLeast(1)
            for (i in 0 until count) {
                val cx = (i + 0.5f) * size.width / count
                val played = cx <= x
                val near = exp(-((cx - x) / (3 * step)).let { it * it })
                val dance = if (played) 1 + 0.3f * f.life * sin(f.time * 7 + i * 1.7f) else 1f
                val tall = (f.shape[i % f.shape.size] * 22 * dance + near * (4 + 10 * f.held)) * dp
                val h = tall.coerceIn(4 * dp, maxOf(4 * dp, size.height))
                drawRoundRect(if (played) f.colorAt(cx / size.width) else f.rest, Offset(cx - 1.75f * dp, mid - h / 2),
                    Size(3.5f * dp, h), CornerRadius(1.75f * dp))
            }
        }
        // Beads swell as the song passes through them.
        "beads" -> {
            val count = (size.width / (13 * dp)).toInt().coerceAtLeast(2)
            for (i in 0 until count) {
                val cx = (i + 0.5f) * size.width / count
                val away = (x - cx) / (13 * dp)
                val near = exp(-(away * away) / 2.2f)
                val ripple = if (away > 0) sin(f.time * 5 + away * 0.9f) * exp(-away / 7) * f.life else 0f
                drawCircle(if (cx <= x) f.colorAt(cx / size.width) else f.rest,
                    (3 + near * (1.6f + f.held) + ripple * 1.3f) * dp, Offset(cx, mid))
            }
            drawCircle(head, (6.5f + 2.5f * f.held) * dp, Offset(x, mid))
        }
        // A glass tube that fills, its edge sloshing and bubbles rising through it.
        "liquid" -> {
            val tall = minOf((18 + 6 * f.held) * dp, size.height)
            val top = mid - tall / 2
            val tube = Path().apply { addRoundRect(RoundRect(Rect(0f, top, size.width, top + tall), CornerRadius(tall / 2))) }
            clipPath(tube) {
                drawRect(f.rest, Offset(0f, top), Size(size.width, tall))
                fun fill(delay: Float, reach: Float) = Path().apply {
                    moveTo(0f, top)
                    for (n in 0..12) {
                        val slosh = sin(n / 12f * TAU * 0.8f + f.time * 3.2f + delay) * 5 * dp * f.life
                        lineTo((x + reach + slosh).coerceAtLeast(0f), top + tall * n / 12)
                    }
                    lineTo(0f, top + tall)
                    close()
                }
                if (f.at > 0f) {
                    drawPath(fill(1.9f, 5 * dp), head, alpha = 0.4f)
                    drawPath(fill(0f, 0f), brush)
                    for (i in 0 until 9) {
                        val rise = (f.time * (0.25f + i % 3 * 0.1f) + i * 0.37f) % 1f
                        val bx = x * ((i * 0.618f + 0.1f) % 1f) + sin(f.time * 2 + i) * 2 * dp
                        drawCircle(Color.White, (1.2f + i % 3 * 0.7f) * dp, Offset(bx, top + tall * (1.1f - 1.2f * rise)),
                            alpha = 0.45f * f.life)
                    }
                }
            }
        }
        // A bright head with a glow, trailing sparks.
        "comet" -> {
            line(x, size.width, 2.5f * dp, SolidColor(f.rest))
            line(0f, x, 2.5f * dp, brush)
            val tail = minOf(x, 90 * dp)
            if (tail > 0) {
                val path = Path().apply {
                    moveTo(x - tail, mid); lineTo(x, mid - 5 * dp); lineTo(x, mid + 5 * dp); close()
                }
                drawPath(path, Brush.horizontalGradient(listOf(head.copy(alpha = 0f), head), x - tail, x))
                for (i in 0 until 14) {
                    val age = (f.time * 0.6f + i * 0.271f) % 1f
                    val drift = sin(i * 7.3f) * age * 15 * dp
                    drawCircle(head, (2.2f * (1 - age) + 0.4f) * dp, Offset(x - age * tail, mid + drift), alpha = (1 - age) * 0.9f * f.life)
                }
            }
            val glow = (15 + 3 * sin(f.time * 4) * f.life + 8 * f.held) * dp
            drawCircle(Brush.radialGradient(listOf(head.copy(alpha = 0.55f), head.copy(alpha = 0f)), Offset(x, mid), glow),
                glow, Offset(x, mid))
            drawCircle(head, 6 * dp, Offset(x, mid))
            drawCircle(Color.White, 2.5f * dp, Offset(x, mid), alpha = 0.9f)
        }
        else -> {
            line(0f, size.width, 5 * dp, SolidColor(f.rest))
            line(0f, x, 5 * dp, brush)
            drawCircle(head, (8 + 3 * f.held) * dp, Offset(x, mid))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekBar(player: Player, ui: PlayerUi, onDark: Boolean = false) {
    if (ui.live) {
        if (ui.error.isEmpty()) Text("Live", style = MaterialTheme.typography.labelLarge,
            color = if (onDark) Color.White else MaterialTheme.colorScheme.primary)
        return
    }
    val look by SettingsStore.state.collectAsState()
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    // The player reports twice a second; this glides between reports.
    val glide = remember { Animatable(ui.fraction) }
    LaunchedEffect(ui.fraction, dragging) {
        if (dragging) return@LaunchedEffect
        val step = abs(ui.fraction - glide.value)
        when {
            look.seekMotion == "off" -> glide.snapTo(ui.fraction)
            step > 0.02f -> glide.animateTo(ui.fraction, spring(stiffness = Spring.StiffnessMediumLow))
            else -> glide.animateTo(ui.fraction, tween(500, easing = LinearEasing))
        }
    }
    Column {
        // Material's slider does the touch and accessibility work; the look is all in the track.
        Slider(
            value = if (dragging) dragValue else ui.fraction,
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = {
                if (ui.duration > 0) player.seekTo((dragValue * ui.duration).toLong())
                scope.launch { glide.snapTo(dragValue); dragging = false }
            },
            enabled = ui.duration > 0,
            modifier = Modifier.semantics { contentDescription = "Position in the song" },
            thumb = { Spacer(Modifier.size(16.dp, 40.dp)) },
            track = {
                SeekTrack(look, look.seekStyle, ui.playing, dragging, ui.title, ui.artwork, onDark) {
                    if (dragging) dragValue else glide.value
                }
            },
        )
        Row(Modifier.fillMaxWidth()) {
            val color = if (onDark) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
            Text(clock(if (dragging) (dragValue * ui.duration).toLong() else ui.position),
                style = MaterialTheme.typography.labelMedium, color = color, modifier = Modifier.weight(1f))
            Text(clock(ui.duration), style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

/** Every look moving side by side, with its colour, motion and size. */
@Composable
fun SeekBarPicker(artwork: String, modifier: Modifier = Modifier) {
    val s by SettingsStore.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SEEK_STYLES.chunked(2).forEach { pair ->
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (key, label) ->
                    val chosen = s.seekStyle == key
                    val card = RoundedCornerShape(16.dp)
                    Column(
                        Modifier.weight(1f).clip(card).background(scheme.surfaceContainerHighest)
                            .border(2.dp, if (chosen) scheme.primary else Color.Transparent, card)
                            .selectable(chosen, role = Role.RadioButton) { SettingsStore.update { it.copy(seekStyle = key) } }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        SeekTrack(s, key, playing = true, held = false, seed = label, artwork, onDark = false) { 0.62f }
                        Text(label, style = MaterialTheme.typography.labelLarge,
                            color = if (chosen) scheme.primary else scheme.onSurface)
                    }
                }
            }
        }
        LookChips("Colour", SEEK_COLORS, s.seekColor) { v -> SettingsStore.update { it.copy(seekColor = v) } }
        LookChips("Motion", SEEK_MOTIONS, s.seekMotion) { v -> SettingsStore.update { it.copy(seekMotion = v) } }
        Text("Size", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        Slider(s.seekSize, { v -> SettingsStore.update { it.copy(seekSize = v) } }, valueRange = 0.7f..1.5f,
            modifier = Modifier.semantics { contentDescription = "Seek bar size" })
    }
}

@Composable
private fun LookChips(title: String, options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (key, label) -> FilterChip(selected = key == value, onClick = { onPick(key) }, label = { Text(label) }) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeekBarSheet(artwork: String, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Seek bar", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp))
            SeekBarPicker(artwork)
        }
    }
}
