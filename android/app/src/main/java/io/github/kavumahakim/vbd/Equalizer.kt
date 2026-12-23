package io.github.kavumahakim.vbd

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** The equalizer's bands and ready-made sounds. The gains in use are [Settings.equalizer]. */
object Equalizer {
    const val FLAT = "0,0,0,0,0"
    const val MAX_DB = 12
    val BANDS = listOf(60, 230, 910, 3600, 14000)
    val PRESETS = listOf(
        "Flat" to FLAT,
        "Bass boost" to "7,4,0,0,0",
        "Treble boost" to "0,0,0,4,6",
        "Full bass & treble" to "10,5,0,5,10",
        "Vocal" to "-3,0,4,4,0",
        "Rock" to "5,2,-2,2,4",
        "Dance" to "6,3,0,2,3",
        "Acoustic" to "3,2,1,2,2",
        "Night" to "-4,0,2,2,-3",
    )

    /** "7,4,0,0,0" as decibels for each band; flat when it makes no sense. */
    fun gains(text: String): List<Int> {
        val found = text.split(',').mapNotNull { it.trim().toIntOrNull()?.coerceIn(-MAX_DB, MAX_DB) }
        return if (found.size == BANDS.size) found else BANDS.map { 0 }
    }
}

/** Shapes the sound by [Settings.equalizer] as it plays: one peaking filter for each band. */
@UnstableApi
class EqualizerProcessor(private val gains: () -> String = { SettingsStore.current.equalizer }) : BaseAudioProcessor() {
    private class Filter(val b0: Float, val b1: Float, val b2: Float, val a1: Float, val a2: Float) {
        /** How many decibels it raises a pitch by, given as a part of the sample rate. */
        fun boost(at: Double): Double {
            fun power(c0: Float, c1: Float, c2: Float): Double {
                val re = c0 + c1 * cos(2 * PI * at) + c2 * cos(4 * PI * at)
                val im = c1 * sin(2 * PI * at) + c2 * sin(4 * PI * at)
                return re * re + im * im
            }
            return 10 * log10(power(b0, b1, b2) / power(1f, a1, a2))
        }
    }

    private var made: String? = null
    private var filters = emptyList<Filter>()
    private var volume = 1f
    private var memory = FloatArray(0)      // two values for each filter and channel

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    private fun make(text: String) {
        val rate = inputAudioFormat.sampleRate
        val gains = Equalizer.gains(text)
        filters = Equalizer.BANDS.zip(gains).filter { (hz, db) -> db != 0 && hz < rate * 0.45 }.map { (hz, db) ->
            // The usual peaking filter from the "Audio EQ Cookbook", about an octave and a half wide.
            val a = 10.0.pow(db / 40.0)
            val w = 2 * PI * hz / rate
            val alpha = sin(w) / (2 * 0.9)
            val a0 = 1 + alpha / a
            Filter(((1 + alpha * a) / a0).toFloat(), (-2 * cos(w) / a0).toFloat(), ((1 - alpha * a) / a0).toFloat(),
                (-2 * cos(w) / a0).toFloat(), ((1 - alpha / a) / a0).toFloat())
        }
        // Loud songs already use the full range, so a boost has to make room for itself.
        // Neighbouring bands overlap, so the most any pitch is raised can be above the highest gain.
        val most = (0..60).map { 20 * 1000.0.pow(it / 60.0) }.filter { it < rate / 2 }
            .maxOf { hz -> filters.sumOf { it.boost(hz / rate) } }.coerceAtLeast(0.0)
        volume = 10.0.pow(-most / 20).toFloat()
        memory = FloatArray(filters.size * inputAudioFormat.channelCount * 2)
        made = text
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // An empty input can be the very buffer replaceOutputBuffer gives back, which cannot be copied into itself.
        if (!inputBuffer.hasRemaining()) return
        val wanted = gains()
        if (wanted != made) make(wanted)
        val out = replaceOutputBuffer(inputBuffer.remaining())
        if (filters.isEmpty()) {
            out.put(inputBuffer)
        } else {
            val channels = inputAudioFormat.channelCount
            repeat(inputBuffer.remaining() / 2) { n ->
                var x = inputBuffer.short * volume
                var m = (n % channels) * filters.size * 2
                for (f in filters) {
                    val y = f.b0 * x + memory[m]
                    memory[m] = f.b1 * x - f.a1 * y + memory[m + 1]
                    memory[m + 1] = f.b2 * x - f.a2 * y
                    x = y
                    m += 2
                }
                out.putShort(x.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        out.flip()
    }

    // What was still inside at the end of the last song came after its format was set, but is not in it.
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) { made = null }
}
