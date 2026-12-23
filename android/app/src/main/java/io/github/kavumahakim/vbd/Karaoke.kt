package io.github.kavumahakim.vbd

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Karaoke mode: turned on in the player, and off again when the app restarts. */
object Karaoke {
    val on = MutableStateFlow(false)

    /** How much of the singer to leave in as a guide, from 0 (none) to [MAX_VOICE]. */
    val voice = MutableStateFlow(0f)
    const val MAX_VOICE = 0.5f

    /** The sound playing is mono, which leaves no way to tell the singing from the music. */
    val mono = MutableStateFlow(false)
}

/**
 * Turns the singing down as a song plays.
 *
 * Singers are nearly always mixed equally into the left and right channels, but so are the
 * drums, the bass and often the keys. So only the notes being sung are turned down: the
 * sound is split into short pieces and those into pitches, the pitch of the singer is looked
 * for in what both channels share, and it and its overtones go down to the level of the
 * music around them. Drums cover all pitches at once and instruments hold theirs still;
 * both count as music. An "s" or a "t" has no pitch, so a trace of those stays.
 */
@UnstableApi
class KaraokeProcessor : BaseAudioProcessor() {
    private val fft = Fft(SIZE)
    private val window = FloatArray(SIZE) { sqrt(0.5 - 0.5 * cos(2 * PI * it / SIZE)).toFloat() }
    private val left = FloatArray(SIZE)         // the last SIZE frames heard
    private val right = FloatArray(SIZE)
    private val outLeft = FloatArray(SIZE)      // the pieces so far, added up
    private val outRight = FloatArray(SIZE)
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val powerLeft = FloatArray(SIZE / 2 + 1)
    private val powerRight = FloatArray(SIZE / 2 + 1)
    private val shared = FloatArray(SIZE / 2 + 1)
    private val middle = FloatArray(SIZE / 2 + 1)   // what both channels share
    private val loud = FloatArray(SIZE / 2 + 1)     // everything
    private val music = FloatArray(SIZE / 2 + 1)    // the level that is not the singer's
    private val peaks = FloatArray(SIZE / 2 + 1)    // the root of how far the middle stands out above it
    private val ringing = FloatArray(SIZE / 2 + 1)  // what a sung note leaves behind as it fades
    private val past = FloatArray((SIZE / 2 + 1) * PAST)        // the last PAST levels of each pitch
    private val sorted = FloatArray((SIZE / 2 + 1) * PAST)      // the same in order, for the middle one
    private val around = FloatArray(2 * NEAR + 1)
    private var pieces = 0          // how many went into [past]
    private var pitch = 0f          // the singer's, in Hz; 0 before the first note
    private var singing = 0         // pieces to go on for after the pitch was last clear
    private var waiting = 0         // frames heard since the last piece
    private var lead = SIZE - HOP   // frames still to drop: the silence before the song
    private var held = 0L           // frames heard but not passed on yet
    private var mix = 0f            // 0 is the song as it is, 1 is karaoke with no singer
    private var alikeFrames = 0L    // how long both channels have been the same

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val stereo = inputAudioFormat.channelCount == 2 && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
        Karaoke.mono.value = !stereo
        // Anything else passes through untouched.
        return if (stereo) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        for (a in listOf(left, right, outLeft, outRight, powerLeft, powerRight, shared, ringing)) a.fill(0f)
        pieces = 0
        pitch = 0f
        singing = 0
        waiting = 0
        lead = SIZE - HOP
        held = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // An empty input can be the very buffer replaceOutputBuffer gives back.
        if (!inputBuffer.hasRemaining()) return
        val frames = inputBuffer.remaining() / 4
        val out = replaceOutputBuffer((waiting + frames) / HOP * HOP * 4)
        var loudest = 0
        var widest = 0
        repeat(frames) {
            val l = inputBuffer.short.toInt()
            val r = inputBuffer.short.toInt()
            loudest = maxOf(loudest, abs(l), abs(r))
            widest = maxOf(widest, abs(l - r))
            hear(l.toFloat(), r.toFloat(), out)
        }
        held += frames
        held -= out.position() / 4
        out.flip()
        // Mono songs are often stored as two equal channels. A silent stretch says nothing either way.
        if (widest > ALIKE) alikeFrames = 0 else if (loudest > AUDIBLE) alikeFrames += frames
        Karaoke.mono.value = alikeFrames > inputAudioFormat.sampleRate * MONO_AFTER_SECONDS
    }

    /** The end of the song is still inside: silence after it brings it out, once the sound before it has been taken. */
    override fun getOutput(): ByteBuffer {
        if (super.isEnded() && held > 0) {
            val out = replaceOutputBuffer((held.toInt() + SIZE + HOP) * 4)
            while (out.position() / 4 < held) hear(0f, 0f, out)
            out.limit(held.toInt() * 4).position(0)
            held = 0
        }
        return super.getOutput()
    }

    override fun isEnded(): Boolean = super.isEnded() && held <= 0

    private fun hear(l: Float, r: Float, out: ByteBuffer) {
        left[SIZE - HOP + waiting] = l
        right[SIZE - HOP + waiting] = r
        if (++waiting < HOP) return
        waiting = 0
        val target = if (Karaoke.on.value && !Karaoke.mono.value) 1 - Karaoke.voice.value else 0f
        // Off costs nothing, and gives back exactly what came in.
        if (mix > 0 || target > 0) removeVoice() else pieces = 0
        val step = 1f / (inputAudioFormat.sampleRate / 10)      // fades over a tenth of a second, so it never clicks
        for (i in 0 until HOP) {
            mix += (target - mix).coerceIn(-step, step)
            if (lead > 0) { lead--; continue }
            out.putShort(blend(left[i], outLeft[i]))
            out.putShort(blend(right[i], outRight[i]))
        }
        for (a in listOf(left, right, outLeft, outRight)) a.copyInto(a, 0, HOP, SIZE)
        outLeft.fill(0f, SIZE - HOP)
        outRight.fill(0f, SIZE - HOP)
    }

    /** Adds the last [SIZE] frames without the voice to [outLeft] and [outRight]. */
    private fun removeVoice() {
        // Both channels go through one transform, as its real and imaginary halves.
        for (i in 0 until SIZE) { re[i] = left[i] * window[i]; im[i] = right[i] * window[i] }
        fft.run(re, im)
        val perBin = inputAudioFormat.sampleRate.toFloat() / SIZE
        val first = (LOWEST_HZ / perBin).toInt()
        val last = minOf((HIGHEST_HZ / perBin).toInt(), SIZE / 2 - 1)
        for (k in first..last) {
            val n = SIZE - k
            val lr = (re[k] + re[n]) / 2
            val li = (im[k] - im[n]) / 2
            val rr = (im[k] + im[n]) / 2
            val ri = (re[n] - re[k]) / 2
            val pl = lr * lr + li * li
            val pr = rr * rr + ri * ri
            powerLeft[k] = (powerLeft[k] + pl) / 2
            powerRight[k] = (powerRight[k] + pr) / 2
            shared[k] = (shared[k] + lr * rr + li * ri) / 2
            // 1 where both channels carry the same, 0 where they have nothing in common.
            val alike = 2 * shared[k] / (powerLeft[k] + powerRight[k] + 1f)
            loud[k] = sqrt(pl + pr)
            middle[k] = ((alike - 0.55f) / 0.35f).coerceIn(0f, 1f) * loud[k]
        }
        drumLevels(first, last)
        for (k in first..last) {
            music[k] = maxOf(music[k], usualLevel(k))
            peaks[k] = sqrt(maxOf(middle[k] - music[k], 0f))
        }
        pieces++
        findPitch(perBin, last)
        for (k in first..last) {
            val hz = k * perBin
            var note = 0f
            if (singing > 0 && hz > pitch * 0.8f) {
                val overtone = maxOf((hz / pitch).roundToInt(), 1)
                val width = minOf(2.2f * perBin + 0.03f * hz, pitch / 2 + 1)    // room for vibrato
                note = (3 * (1 - abs(hz - overtone * pitch) / width)).coerceIn(0f, 1f)
            }
            ringing[k] = maxOf(ringing[k] * RING, note * peaks[k] * peaks[k])
            val gain = (maxOf(music[k] * 0.7f, loud[k] - 1.4f * ringing[k]) / (loud[k] + 1e-3f)).coerceIn(FLOOR, 1f)
            re[k] *= gain; im[k] *= gain
            re[SIZE - k] *= gain; im[SIZE - k] *= gain
        }
        if (singing > 0) singing--
        // The way back is the same transform with the halves swapped.
        fft.run(im, re)
        val scale = 1f / (2 * SIZE)     // four pieces overlap, which adds up to 2
        for (i in 0 until SIZE) {
            outLeft[i] += re[i] * window[i] * scale
            outRight[i] += im[i] * window[i] * scale
        }
    }

    /** Into [music], the middle level of the pitches around each one: high when a drum fills them all, low beside a note. */
    private fun drumLevels(first: Int, last: Int) {
        fun at(k: Int) = middle[k.coerceIn(first, last)]
        for (i in around.indices) around[i] = at(first - NEAR + i)
        around.sort()
        for (k in first..last) {
            music[k] = around[NEAR]
            replace(around, 0, around.size, at(k - NEAR), at(k + NEAR + 1))
        }
    }

    /** The middle one of this pitch's last levels, which a held instrument keeps up and a melody does not. Notes the new level too. */
    private fun usualLevel(k: Int): Float {
        val from = k * PAST
        val n = minOf(pieces, PAST)
        val usual = if (n == 0) 0f else (sorted[from + (n - 1) / 2] + sorted[from + n / 2]) / 2
        val slot = from + pieces % PAST
        if (n < PAST) {
            sorted[from + n] = Float.MAX_VALUE
            replace(sorted, from, n + 1, Float.MAX_VALUE, loud[k])
        } else {
            replace(sorted, from, PAST, past[slot], loud[k])
        }
        past[slot] = loud[k]
        return usual
    }

    /** Swaps one value for another in the [size] sorted ones at [from], and keeps them sorted. */
    private fun replace(a: FloatArray, from: Int, size: Int, old: Float, new: Float) {
        var i = from
        while (i < from + size - 1 && a[i] < old) i++
        while (i < from + size - 1 && a[i + 1] < new) { a[i] = a[i + 1]; i++ }
        while (i > from && a[i - 1] > new) { a[i] = a[i - 1]; i-- }
        a[i] = new
    }

    /** Sets [pitch] to the one whose overtones best explain [peaks], and [singing] if it does so clearly. */
    private fun findPitch(perBin: Float, last: Int) {
        fun peak(at: Float): Float {
            val k = at.toInt()
            return if (k >= last) 0f else peaks[k] + (at - k) * (peaks[k + 1] - peaks[k])
        }
        fun near(hz: Float) = (hz / perBin).let { maxOf(peak(it), peak(it - 0.7f), peak(it + 0.7f)) }
        var best = 0f
        var bestHz = 0f
        for (hz in PITCHES) {
            var sum = 0f
            var weights = 0f
            var weight = 1f
            for (h in 1..12) {
                if (h * hz >= TOP_NOTE_HZ) break
                // Loud halfway between the overtones means that the real pitch is another one.
                sum += weight * (near(h * hz) - 0.6f * near((h - 0.5f) * hz))
                weights += weight
                weight *= 0.86f
            }
            var score = sum / sqrt(weights)
            // A melody moves in small steps more often than in leaps.
            if (pitch > 0) score *= 1 + 0.25f * exp(-(12 * log2(hz / pitch)).pow(2) / 4)
            if (score > best) { best = score; bestHz = hz }
        }
        var all = 0f
        for (k in (LOWEST_NOTE_HZ / perBin).toInt()..(TOP_NOTE_HZ / perBin).toInt()) all += peaks[k] * peaks[k]
        if (best > CLEAR * sqrt(all) && best > 1f) {
            pitch = bestHz
            singing = 3
        }
    }

    private fun blend(own: Float, music: Float): Short =
        (own + mix * (music - own)).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    private companion object {
        const val SIZE = 4096           // about 90 ms: long enough to tell notes apart
        const val HOP = SIZE / 4
        const val PAST = 40             // pieces, nearly a second
        const val NEAR = 12             // pitches on each side, about 130 Hz
        const val RING = 0.92f          // an echo is followed as it fades
        const val FLOOR = 0.03f
        const val LOWEST_HZ = 100f
        const val HIGHEST_HZ = 16000f
        const val LOWEST_NOTE_HZ = 140f
        const val TOP_NOTE_HZ = 5000f
        const val CLEAR = 0.2f
        val PITCHES = FloatArray(144) { LOWEST_NOTE_HZ * 2f.pow(it / 48f) }     // quarter tones up to about 1100 Hz
        const val ALIKE = 60            // about -55 dB
        const val AUDIBLE = 600
        const val MONO_AFTER_SECONDS = 3
    }
}

/** A Fourier transform in place; [size] is a power of two. */
internal class Fft(private val size: Int) {
    private val cos = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sin = FloatArray(size / 2) { sin(2 * PI * it / size).toFloat() }
    private val order = IntArray(size) { Integer.reverse(it) ushr (Integer.numberOfLeadingZeros(size) + 1) }

    fun run(re: FloatArray, im: FloatArray) {
        for (i in 0 until size) {
            val j = order[i]
            if (j > i) {
                val r = re[i]; re[i] = re[j]; re[j] = r
                val m = im[i]; im[i] = im[j]; im[j] = m
            }
        }
        var half = 1
        while (half < size) {
            val step = size / (2 * half)
            for (start in 0 until size step 2 * half) for (i in 0 until half) {
                val a = start + i
                val b = a + half
                val c = cos[i * step]
                val s = sin[i * step]
                val r = re[b] * c + im[b] * s
                val m = im[b] * c - re[b] * s
                re[b] = re[a] - r; im[b] = im[a] - m
                re[a] += r; im[a] += m
            }
            half *= 2
        }
    }
}

/** ExoPlayer's usual renderers, with [KaraokeProcessor] and [EqualizerProcessor] on the way to the speaker. */
@UnstableApi
class KaraokeRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParameters: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
            .setAudioProcessorChain(soundChain(KaraokeProcessor(), EqualizerProcessor()))
            .build()
}

/** [processors], then the player's own silence skipping, speed and key. */
@UnstableApi
internal fun soundChain(vararg processors: AudioProcessor): AudioProcessorChain {
    val keyChanger = SonicAudioProcessor()
    val usual = DefaultAudioSink.DefaultAudioProcessorChain(processors, SilenceSkippingAudioProcessor(), keyChanger)
    val all = usual.audioProcessors.map { if (it === keyChanger) EndsOnce(it) else it }.toTypedArray()
    return object : AudioProcessorChain by usual {
        override fun getAudioProcessors() = all
    }
}

/**
 * Media3's speed and key changer, told only once that the sound has ended. With another
 * processor before it, it is told again and again, and at some keys (such as -2 at 44.1 kHz)
 * it answers each time with one more frame: the song never ends and no other one starts.
 */
@UnstableApi
private class EndsOnce(private val inner: AudioProcessor) : AudioProcessor by inner {
    private var ended = false

    override fun queueEndOfStream() {
        if (ended) return
        ended = true
        inner.queueEndOfStream()
    }

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        ended = false
        inner.flush(streamMetadata)
    }

    // "by" leaves out what the interface has a default for.
    override fun getDurationAfterProcessorApplied(durationUs: Long) = inner.getDurationAfterProcessorApplied(durationUs)
}
