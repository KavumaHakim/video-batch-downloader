package io.github.kavumahakim.vbd

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import com.google.common.collect.ImmutableList
import io.github.kavumahakim.vbd.ui.keyOf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The equalizer, the key, clip times and what counts as a new upload. */
class SoundTest {
    /** How many decibels the equalizer changes a tone by; [before] is what it was used for first. */
    private fun change(hz: Int, gains: String, rate: Int = 44100, before: (EqualizerProcessor) -> Unit = {}): Double {
        val processor = EqualizerProcessor { gains }
        before(processor)
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(rate * 4).order(ByteOrder.nativeOrder())
        repeat(rate) { i ->
            val s = (sin(2 * PI * hz * i / rate) * 8000).toInt().toShort()
            input.putShort(s).putShort(s)
        }
        input.flip()
        processor.queueInput(input)
        val out = processor.output
        var sum = 0.0
        repeat(rate) { i ->
            val left = out.short.toDouble()
            assertEquals("both sides alike", left.toInt(), out.short.toInt())
            if (i >= rate / 2) sum += left * left
        }
        return 20 * log10(sqrt(sum / (rate / 2)) / (8000 / sqrt(2.0)))
    }

    @Test fun equalizerRaisesItsBandAgainstTheRest() {
        assertEquals(0.0, change(1000, Equalizer.FLAT), 0.05)
        assertEquals("a boost makes room for itself", 0.0, change(60, "9,0,0,0,0"), 0.5)
        assertEquals(-9.0, change(3600, "9,0,0,0,0"), 0.5)
        assertEquals(-6.0, change(910, "0,0,-6,0,0"), 0.5)
        assertEquals(listOf(0, 0, 0, 0, 0), Equalizer.gains("rubbish"))
        assertEquals(listOf(12, 0, 0, 0, -12), Equalizer.gains("99,0,0,0,-99"))
    }

    @Test fun noPresetMakesAnyPitchLouderThanItWas() {
        for ((name, gains) in Equalizer.PRESETS) for (hz in listOf(30, 60, 100, 230, 500, 910, 2000, 3600, 9000, 14000, 17000))
            assertTrue("$name at $hz", change(hz, gains) < 0.3)
        val full = Equalizer.PRESETS.toMap().getValue("Full bass & treble")
        for (hz in listOf(60, 14000)) assertTrue("$hz against the voice", change(hz, full) - change(910, full) > 8)
    }

    /** The end of one song reaches the equalizer after the next one's format does. */
    @Test fun equalizerFollowsTheNextSongsRate() {
        val gains = "0,0,0,0,9"
        val switched = change(12000, gains, 48000) { p ->
            p.configure(AudioProcessor.AudioFormat(22050, 2, C.ENCODING_PCM_16BIT))
            p.flush(AudioProcessor.StreamMetadata.DEFAULT)
            p.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            p.queueInput(ByteBuffer.allocateDirect(400).order(ByteOrder.nativeOrder()))
            p.output
        }
        assertEquals(change(12000, gains, 48000), switched, 0.05)
    }

    @Test fun karaokeKeepsTheEndOfTheSong() {
        val processor = KaraokeProcessor()
        processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(20_000 * 4).order(ByteOrder.nativeOrder())
        repeat(20_000) { i -> input.putShort((i + 1).toShort()).putShort((i + 1).toShort()) }
        input.flip()
        processor.queueInput(input)
        processor.queueEndOfStream()        // before what it gave so far was taken
        val heard = mutableListOf<Int>()
        while (!processor.isEnded) {
            val out = processor.output
            while (out.hasRemaining()) { heard += out.short.toInt(); out.short }
        }
        assertEquals((1..20_000).toList(), heard)
    }

    @Test fun keyComesBackFromThePitch() {
        for (key in -6..6) assertEquals(key, keyOf(2f.pow(key / 12f)))
    }

    /** At some keys the sound once never ended, which also held up every song after it. */
    @Test(timeout = 60_000) fun everyKeyPlaysToTheEnd() {
        for (rate in listOf(44_100, 48_000)) for (key in -6..6) for (blocks in listOf(100, 101, 107)) {
            val chain = soundChain(KaraokeProcessor(), EqualizerProcessor { Equalizer.FLAT })
            chain.applyPlaybackParameters(PlaybackParameters(1f, 2f.pow(key / 12f)))
            val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
            pipeline.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            var frames = 0
            fun take(): Boolean {
                val out = pipeline.output
                frames += out.remaining() / 4
                return out.hasRemaining().also { out.position(out.limit()) }
            }
            repeat(blocks) { b ->
                val input = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder())
                repeat(1024) { i -> (sin((b * 1024 + i) * 0.05) * 9000).toInt().toShort().let { input.putShort(it).putShort(it) } }
                input.flip()
                while (input.hasRemaining()) { pipeline.queueInput(input); while (take()) Unit }
            }
            pipeline.queueEndOfStream()
            while (!pipeline.isEnded) {
                take()
                assertTrue("key $key at $rate never ends", frames < blocks * 1024 + 100)
            }
            assertEquals("key $key at $rate", blocks * 1024.0, frames.toDouble(), 5.0)
        }
    }

    @Test fun clipTimes() {
        assertEquals(90, Clip.seconds("90"))
        assertEquals(90, Clip.seconds(" 1:30 "))
        assertEquals(3723, Clip.seconds("1:02:03"))
        for (bad in listOf("", "1:", "1:75", "a", "-5", "1:2:3:4")) assertNull(bad, Clip.seconds(bad))
        assertNull(Clip.of("0:30", "0:30"))
        assertEquals("0.30-1.05", Clip.of("0:30", "1:05")?.fileLabel)
    }

    private fun upload(id: String) = Upload(id, "https://youtu.be/$id", "Song $id", "")

    @Test fun onlyWhatWasNotThereBeforeIsNew() {
        val first = Follow("u", "Adele", "", auto = true, seen = listOf("b", "a"))
        val second = first.updated(listOf(upload("c"), upload("b"), upload("a")))
        assertEquals(listOf("c"), second.news.map { it.id })
        assertEquals(second, second.updated(listOf(upload("c"), upload("b"))))
        // "c" was deleted, so an older one shows up at the end of the list: not news.
        assertEquals(second, second.updated(listOf(upload("b"), upload("a"))))
        assertEquals(listOf(second), Follows.parse(Follows.format(listOf(second))))
    }

    @Test fun waitsForStreamsAndMembersOnlyVideos() {
        fun entry(id: String, vararg more: Pair<String, String>) =
            JSONObject(mapOf("id" to id, "url" to "https://youtu.be/$id", "title" to id) + more)
        val seen = Follows.uploads(listOf(entry("a"), entry("b", "live_status" to "is_upcoming"),
            entry("c", "availability" to "subscriber_only"), entry("d", "live_status" to "was_live")))
        assertEquals(listOf("a", "d"), seen.map { it.id })
        assertTrue(seen.all { it.url.isNotEmpty() })
    }

    @Test fun sleepTimerLabel() {
        assertEquals("30 min left", SleepTimer.label(30 * 60_000L + 5, now = 5))
        assertEquals("1 min left", SleepTimer.label(6000, now = 5000))
        assertEquals("End of song", SleepTimer.label(SleepTimer.END_OF_SONG, now = 0))
    }

    /** The player hands over an empty buffer now and then; copying it once failed every song. */
    @Test fun takesAnEmptyBuffer() {
        for (processor in listOf(EqualizerProcessor { Equalizer.FLAT }, EqualizerProcessor { "7,4,0,0,0" }, KaraokeProcessor())) {
            processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
            processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
            processor.queueInput(AudioProcessor.EMPTY_BUFFER)
            assertEquals(0, processor.output.remaining())
        }
    }
}
