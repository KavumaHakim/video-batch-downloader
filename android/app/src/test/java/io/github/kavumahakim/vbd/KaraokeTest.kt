package io.github.kavumahakim.vbd

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class KaraokeTest {
    private val rate = 44100

    @After fun off() { Karaoke.on.value = false; Karaoke.mono.value = false; Karaoke.voice.value = 0f }

    /** How loud the left channel is after a warm-up, given each channel's sound at a time in seconds. */
    private fun loudness(seconds: Int = 2, sound: (Double) -> Pair<Double, Double>): Double {
        val processor = KaraokeProcessor()
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        var sum = 0.0
        var count = 0
        val block = rate / 10
        repeat(seconds * 10) { b ->
            val input = ByteBuffer.allocateDirect(block * 4).order(ByteOrder.nativeOrder())
            repeat(block) { i ->
                val (left, right) = sound((b * block + i) / rate.toDouble())
                input.putShort((left * 10000).toInt().toShort()).putShort((right * 10000).toInt().toShort())
            }
            input.flip()
            processor.queueInput(input)
            val out = processor.output
            while (out.hasRemaining()) {
                val left = out.short.toDouble()
                out.short
                if (b >= seconds * 10 - 5) { sum += left * left; count++ }
            }
        }
        return sqrt(sum / count)
    }

    private fun tone(hz: Int, t: Double) = sin(2 * PI * hz * t)

    /** A melody around [hz] with overtones and vibrato, a new note every 0.4 s; [late] shifts its overtones as an echo does. */
    private fun sing(hz: Int, t: Double, late: Double = 0.0): Double {
        val note = hz * listOf(1.0, 1.125, 1.25, 0.94)[(t / 0.4).toInt() % 4]
        return (1..8).sumOf { h -> sin(h * (2 * PI * note * t + 0.8 * sin(2 * PI * 5.5 * t)) + late * h * h) / h } * 0.3
    }
    private val voice = { t: Double -> sing(300, t) to sing(300, t) + 0.05 * tone(3000, t) }

    @Test fun removesTheMiddleAndKeepsBassAndSides() {
        val before = loudness(sound = voice)
        Karaoke.on.value = true
        assertTrue("voice", loudness(sound = voice) < before / 3)
        assertTrue("guitar on one side", loudness { t -> tone(1000, t) to 0.0 } > before / 2)
        assertTrue("bass", loudness { t -> tone(60, t) to tone(60, t) + 0.1 * tone(3000, t) } > before / 2)
    }

    @Test fun keepsCymbals() {
        val cymbals = { t: Double -> tone(12000, t) to tone(12000, t) + 0.1 * tone(3000, t) }
        val before = loudness(sound = cymbals)
        Karaoke.on.value = true
        assertTrue(loudness(sound = cymbals) > before / 2)
    }

    @Test fun keepsAsMuchOfTheSingerAsAsked() {
        val before = loudness(sound = voice)
        Karaoke.on.value = true
        Karaoke.voice.value = 0.5f
        assertEquals(before / 2, loudness(sound = voice), before / 10)
    }

    @Test fun leavesMonoSongsAlone() {
        Karaoke.on.value = true
        assertTrue(loudness(5) { t -> tone(1000, t) to tone(1000, t) } > 6000)
        assertTrue(Karaoke.mono.value)
        loudness(sound = voice)
        assertFalse(Karaoke.mono.value)
    }

    /** Everything that comes out for [frames] of [sound], the end of the song included. */
    private fun play(frames: Int, block: Int, sound: (Int) -> Pair<Int, Int>): List<Int> {
        val processor = KaraokeProcessor()
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val out = mutableListOf<Int>()
        fun take() = processor.output.let { while (it.hasRemaining()) { out += it.short.toInt(); it.short } }
        for (from in 0 until frames step block) {
            val n = minOf(block, frames - from)
            val input = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
            repeat(n) { sound(from + it).let { (l, r) -> input.putShort(l.toShort()).putShort(r.toShort()) } }
            input.flip()
            processor.queueInput(input)
            take()
        }
        processor.queueEndOfStream()
        take()
        assertTrue(processor.isEnded)
        return out
    }

    @Test fun losesNoSoundAndStaysInStep() {
        val song = { i: Int -> (i * 37 % 20011 - 10000) to (i * 91 % 17011 - 8000) }
        for (frames in listOf(500, 4096, 30_001)) assertEquals(List(frames) { song(it).first }, play(frames, 777, song))
        Karaoke.on.value = true
        assertEquals(30_001, play(30_001, 777, song).size)
    }

    @Test fun removesAHighVoiceAndItsEcho() {
        val voice = { t: Double -> (sing(850, t) + 0.3 * sing(850, t, 1.0)) to (sing(850, t) + 0.3 * sing(850, t, 2.5)) }
        val before = loudness(sound = voice)
        Karaoke.on.value = true
        assertTrue(loudness(sound = voice) < before / 3)
    }

    /** Drums and keys sit in the middle like the singer; losing them once left hardly any music. */
    @Test fun keepsDrumsAndKeysInTheMiddle() {
        val noise = java.util.Random(1).let { r -> DoubleArray(rate) { r.nextGaussian() * 0.3 } }
        val side = { t: Double -> 0.05 * tone(3000, t) }
        val snare = { t: Double -> (noise[(t * rate).toInt() % rate] * Math.exp(-(t % 0.25) * 20)).let { it to it + side(t) } }
        val keys = { t: Double -> listOf(220, 277, 330, 440, 554, 660).sumOf { tone(it, t) * 0.15 }.let { it to it + side(t) } }
        for ((name, sound) in listOf("snare" to snare, "keys" to keys)) {
            Karaoke.on.value = false
            val before = loudness(sound = sound)
            Karaoke.on.value = true
            assertTrue(name, loudness(sound = sound) > before * 0.7)
        }
    }
}
