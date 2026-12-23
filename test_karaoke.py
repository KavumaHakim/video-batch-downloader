"""Checks karaoke's sound and that the player prepares the next song. Run: python -m unittest test_karaoke"""

import logging
import math
import os
import re
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtWidgets import QApplication

import player
from downloader import find_ffmpeg
from karaoke import FILTER
from media_files import PlayItem
from sound_panel import FLAT, PRESETS, sound_filter

FFMPEG = find_ffmpeg()
LOG = logging.getLogger("test")


def tone(target: Path, left: str, right: str, seconds: int = 20) -> None:
    subprocess.run([FFMPEG, "-y", "-nostdin", "-v", "error", "-f", "lavfi", "-i", f"aevalsrc={left}|{right}:s=44100:d={seconds}",
                    str(target)], check=True)


@unittest.skipUnless(FFMPEG, "needs FFmpeg")
class KaraokeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.app = QApplication.instance() or QApplication([])

    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(folder.cleanup)
        self.dir = Path(folder.name)

    def loudness(self, hz: int, voice: int) -> float:
        """How many dB karaoke changes a sound in the middle of the mix by."""
        sound = f"0.3*sin(2*PI*{hz}*t)"
        graph = FILTER.format(voice=voice / 100, music=1 - voice / 100)
        log = subprocess.run([FFMPEG, "-hide_banner", "-nostdin", "-f", "lavfi", "-i", f"aevalsrc={sound}|{sound}:s=44100:d=2",
                              "-filter_complex", graph + ";[out]volumedetect[v]", "-map", "[v]", "-f", "null", "-"],
                             capture_output=True, text=True, check=True).stderr
        # The filter also measures the sides, which are silent here.
        after = max(float(db) for db in re.findall(r"mean_volume: (-?[\d.]+) dB", log))
        return after - 20 * math.log10(0.3 / math.sqrt(2))

    def test_sound(self) -> None:
        self.assertLess(self.loudness(1000, 0), -18, "voice")
        self.assertGreater(self.loudness(60, 0), -4, "bass")
        self.assertGreater(self.loudness(12000, 0), -4, "cymbals")
        self.assertAlmostEqual(self.loudness(1000, 50), -6, delta=1.5, msg="half the singer")

    def test_full_bass_and_treble(self) -> None:
        def change(hz: int) -> float:
            log = subprocess.run([FFMPEG, "-hide_banner", "-nostdin", "-f", "lavfi", "-i", f"aevalsrc=0.3*sin(2*PI*{hz}*t):s=44100:d=1",
                                  "-af", sound_filter(0, PRESETS["Full bass & treble"]) + ",volumedetect", "-f", "null", "-"],
                                 capture_output=True, text=True, check=True).stderr
            return float(re.search(r"mean_volume: (-?[\d.]+) dB", log)[1]) - 20 * math.log10(0.3 / math.sqrt(2))

        for hz in (60, 14000):
            self.assertAlmostEqual(change(hz), 0, delta=0.4, msg="no louder than before, so it can't distort")
            self.assertGreater(change(hz) - change(910), 7)

    def wait(self, until) -> None:
        deadline = time.monotonic() + 15
        while not until():
            self.assertLess(time.monotonic(), deadline, "timed out")
            self.app.processEvents()
            time.sleep(0.01)

    def test_next_song_is_ready(self) -> None:
        songs = []
        for name in "abc":
            songs.append(self.dir / f"{name}.wav")
            tone(songs[-1], "0.2*sin(2*PI*440*t)", "0.2*sin(2*PI*660*t)")
        mono = self.dir / "mono.wav"
        tone(mono, "0.2*sin(2*PI*440*t)", "0.2*sin(2*PI*440*t)")
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG)
        self.addCleanup(window.shutdown)
        window.play_items([PlayItem(title=p.stem, path=str(p)) for p in (*songs, mono)], replace=True)
        a, b, c, last = window.items
        window.karaoke_btn.setChecked(True)
        self.wait(lambda: window._karaoke_ready.get((b.key, 0, 0, FLAT)))
        self.assertTrue(window._karaoke_playing)

        window.next()               # its sound is there from the first moment
        self.assertTrue(window._karaoke_playing)
        self.wait(lambda: window._karaoke_ready.get((c.key, 0, 0, FLAT)))
        self.assertNotIn((a.key, 0, 0, FLAT), window._karaoke_ready)

        window.voice.setValue(20)
        self.wait(lambda: window._karaoke_ready.get((b.key, 20, 0, FLAT)))
        self.assertTrue(window._karaoke_playing)

        self.wait(lambda: window._karaoke_maker is not None)
        maker = window._karaoke_maker
        window.next()               # skipped to while it is being prepared: carried on with, not begun again
        self.assertEqual(maker.want, (c.key, 20, 0, FLAT))
        self.wait(lambda: window._karaoke_playing)

        self.wait(lambda: window._karaoke_ready.get((last.key, 20, 0, FLAT)) == "")
        self.assertEqual(window.karaoke_note.text(), "")
        window.next()
        self.wait(lambda: "mono" in window.karaoke_note.text())
        self.assertFalse(window._karaoke_playing)

        window.karaoke_btn.setChecked(False)
        self.assertFalse(window.audio_out.isMuted())

    def test_next_stream_is_fetched_ahead(self) -> None:
        song = self.dir / "a.wav"
        tone(song, "0.2*sin(2*PI*440*t)", "0.2*sin(2*PI*660*t)")
        asked = []

        def resolve(url, *_args):
            asked.append(url)
            return {"video_url": str(song), "audio_url": "", "has_video": False, "title": "Streamed", "duration": 20}

        real, player.resolve_stream = player.resolve_stream, resolve
        self.addCleanup(setattr, player, "resolve_stream", real)
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG)
        self.addCleanup(window.shutdown)
        window.play_items([PlayItem(title="a", path=str(song))], replace=True)
        window.karaoke_btn.setChecked(True)
        self.wait(lambda: window._karaoke_playing)
        window.enqueue([PlayItem(title="", page_url="https://example.test/b", audio_only=True)])
        stream = window.items[1]
        self.wait(lambda: window._karaoke_ready.get((stream.key, 0, 0, FLAT)))
        self.assertEqual((asked, stream.title), ([stream.page_url], "Streamed"))

    def test_key_and_equalizer(self) -> None:
        song = self.dir / "a.wav"
        tone(song, "0.1*sin(2*PI*440*t)", "0.1*sin(2*PI*440*t)", 5)
        mono = PlayItem(title="a", path=str(song))
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG, equalizer="7,4,0,0,0")
        self.addCleanup(window.shutdown)
        window.play_items([mono], replace=True)
        self.wait(lambda: window._karaoke_ready.get((mono.key, None, 0, (7, 4, 0, 0, 0))))
        self.assertTrue(window._karaoke_playing and window.audio_out.isMuted())

        window.sound_panel._use_preset("Flat")
        window.sound_panel.set_key(12)
        self.assertEqual(window.sound_panel.key, 6)
        self.wait(lambda: window._karaoke_ready.get((mono.key, None, 6, FLAT)))
        made = window._karaoke_ready[(mono.key, None, 6, FLAT)]
        log = subprocess.run([FFMPEG, "-hide_banner", "-nostdin", "-i", made, "-af", "bandpass=f=622:w=20,volumedetect", "-f", "null", "-"],
                             capture_output=True, text=True, check=True).stderr
        self.assertGreater(float(re.search(r"max_volume: (-?[\d.]+)", log)[1]), -24, "six semitones above 440 Hz is 622 Hz")
        seconds = float(re.search(r"Duration: 00:00:([\d.]+)", log)[1])
        self.assertAlmostEqual(seconds, 5, delta=0.1)

        window.karaoke_btn.setChecked(True)     # a mono song has no karaoke, but keeps its key
        self.wait(lambda: "mono" in window.karaoke_note.text())
        self.assertTrue(window._karaoke_playing)
        window.sound_panel.set_key(0)
        self.wait(lambda: not window._karaoke_playing)
        self.assertFalse(window.audio_out.isMuted())

    def test_queue_goes_on_with_a_key_set(self) -> None:
        songs = []
        for name in "abc":
            songs.append(self.dir / f"{name}.wav")
            tone(songs[-1], "0.1*sin(2*PI*440*t)", "0.1*sin(2*PI*660*t)", 2)
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG)
        self.addCleanup(window.shutdown)
        window.play_items([PlayItem(title=p.stem, path=str(p)) for p in songs], replace=True)
        a, b, c = window.items
        window.sound_panel.set_key(-2)
        self.wait(lambda: window._karaoke_playing)
        self.wait(lambda: window.current is b)
        window.sound_panel.set_key(3)       # changed again as it plays
        self.wait(lambda: window.current is c)
        self.wait(lambda: window.player.mediaStatus() == player.QMediaPlayer.MediaStatus.EndOfMedia)
        window.sound_panel.set_key(1)       # and after the end
        window.play_index(0)
        window.next()
        self.assertIs(window.current, b)
        self.wait(lambda: window.player.playbackState() == player.QMediaPlayer.PlaybackState.PlayingState and window._karaoke_playing)

    def test_sleep_timer(self) -> None:
        songs = []
        for name in "ab":
            songs.append(self.dir / f"{name}.wav")
            tone(songs[-1], "0.1*sin(2*PI*440*t)", "0.1*sin(2*PI*660*t)", 2)
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG)
        self.addCleanup(window.shutdown)
        playing = player.QMediaPlayer.PlaybackState.PlayingState
        window.play_items([PlayItem(title=p.stem, path=str(p)) for p in songs], replace=True)
        window.set_sleep(after_song=True)
        self.wait(lambda: window.sleep_btn.text() == "Sleep")
        self.assertIs(window.current, window.items[0])
        window.next()
        self.wait(lambda: window.player.playbackState() == playing)
        window.set_sleep(30)
        self.assertEqual(window.sleep_btn.text(), "Sleep 30 min")
        window._sleep_at = time.monotonic()
        self.wait(lambda: window.player.playbackState() != playing)
        self.assertEqual(window.sleep_btn.text(), "Sleep")


if __name__ == "__main__":
    unittest.main()
