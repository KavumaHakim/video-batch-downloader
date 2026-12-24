"""Checks the TV channel list, and that a live channel plays as one. Run: python -m unittest test_tv"""

import io
import logging
import os
import subprocess
import tempfile
import threading
import time
import unittest
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtWidgets import QApplication

import player
import tv
import worker_threads
from downloader import find_ffmpeg
from media_files import PlayItem

FFMPEG = find_ffmpeg()
LOG = logging.getLogger("test")
PLAYING = player.QMediaPlayer.PlaybackState.PlayingState

LIST = """#EXTM3U
#EXTINF:-1 tvg-id="BBSTV.ug@SD" tvg-logo="https://i.imgur.com/a.png" group-title="General",BBS TV (Uganda)
https://bbstv.ug/hls/ch01/index.m3u8
#EXTINF:-1 tvg-id="ACW.ug@SD" tvg-logo="" group-title="General;Music",ACW, UG TV (480p) [Not 24/7]
http://live.example/stream.m3u8?token=1
#EXTINF:-1 tvg-id="" tvg-logo="" group-title="Undefined",Plain
https://live.example/plain.m3u8
#EXTINF:-1 tvg-id="" tvg-logo="" http-referrer="https://p.example/" group-title="Music",Wants a referrer (720p)
#EXTVLCOPT:http-referrer=https://p.example/
https://live.example/referrer.m3u8
#EXTINF:-1 tvg-id="" tvg-logo="" group-title="News",Dash
https://live.example/live.mpd
#EXTINF:-1 tvg-id="" tvg-logo="" group-title="News",Flash
rtmp://live.example/live
#EXTINF:-1 tvg-name="HRT 1" tvg-logo="" tvg-id="HRT1.hr" group-title="Croatia",HRT 1 Ⓢ Ⓖ
https://live.example/hrt.m3u8
#EXTINF:-1 tvg-name="Top News" tvg-logo="" group-title="Croatia",Top News Ⓨ
https://www.youtube.com/@topnews/live
https://live.example/no-entry.m3u8
"""


class QuietHandler(SimpleHTTPRequestHandler):
    down = False            # the connection is lost: nobody answers

    def log_message(self, *_args) -> None:
        pass

    def do_GET(self) -> None:
        if not QuietHandler.down:
            super().do_GET()


class TvTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.app = QApplication.instance() or QApplication([])

    def wait(self, until, seconds: int = 20) -> None:
        deadline = time.monotonic() + seconds
        while not until():
            self.assertLess(time.monotonic(), deadline, "timed out")
            self.app.processEvents()
            time.sleep(0.01)

    def serve(self) -> tuple[str, str]:
        """A folder to put a channel in, and where it is served."""
        folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(folder.cleanup)
        server = ThreadingHTTPServer(("127.0.0.1", 0), partial(QuietHandler, directory=folder.name))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.shutdown)
        return folder.name, f"http://127.0.0.1:{server.server_port}"

    def test_list(self) -> None:
        self.assertEqual(tv.parse(LIST), [
            tv.Channel("BBS TV (Uganda)", "https://bbstv.ug/hls/ch01/index.m3u8", "General", "https://i.imgur.com/a.png", "Uganda · General"),
            tv.Channel("ACW, UG TV", "http://live.example/stream.m3u8?token=1", "General;Music", "", "Uganda · General, Music · 480p · Not 24/7"),
            tv.Channel("Plain", "https://live.example/plain.m3u8", "Undefined"),
            tv.Channel("HRT 1", "https://live.example/hrt.m3u8", "Croatia", "", "Croatia · Croatia · Geo-blocked"),
        ])
        self.assertEqual(tv.parse(LIST, "ug")[0].detail, "General", "its own country goes without saying")
        self.assertEqual([c.detail for c in tv.parse(LIST, "general")[:2]], ["Uganda", "Uganda · Music · 480p · Not 24/7"],
                         "nor does its own category")
        self.addCleanup(tv._free_tv.cache_clear)
        with patch.object(tv, "urlopen", side_effect=[OSError("offline"), io.BytesIO(LIST.encode())]) as asked:
            self.assertRaises(OSError, tv.fetch, "freetv/Croatia")
            self.assertEqual([(c.name, c.detail) for c in tv.fetch("freetv/Croatia")], [("HRT 1", "Geo-blocked")])
            self.assertEqual(tv.fetch("freetv/Kenya"), [])
            self.assertEqual(asked.call_count, 2, "one file has every group, but a failure is asked for again")
        self.assertEqual(tv.parse("<html>not a list</html>"), [])

    def test_page(self) -> None:
        lists = {"countries/ug": tv.parse(LIST), "countries/ke": [], "categories/music": tv.parse(LIST)[1:2]}

        def fetch(path: str) -> list[tv.Channel]:
            if path == "countries/fr":
                raise OSError("offline")
            if path == "countries/ug":
                time.sleep(0.3)                 # answers after the country chosen next
            return lists.get(path, [])

        with patch.object(tv, "fetch", fetch):
            page = tv.TvPage(LOG, "countries/ug")
            self.assertEqual(page.path, "countries/ug")
            page.show()
            self.addCleanup(page.close)
            page.group.setCurrentIndex(page.group.findData("ke"))
            self.wait(lambda: "listed for Kenya" in page.status.text())
            end = time.monotonic() + 0.5
            self.wait(lambda: time.monotonic() > end)
            self.assertEqual(page.list.count(), 0, "Uganda's late answer is not Kenya's")
            page.group.setCurrentIndex(page.group.findData("fr"))
            self.wait(lambda: "online" in page.status.text())
            page.group.setCurrentIndex(page.group.findData("ug"))
            self.wait(lambda: page.list.count() == 4)
            page.query.setText("music acw")
            self.assertEqual(page.list.count(), 1)
            asked = []
            page.play_requested.connect(asked.append)
            page.list.itemActivated.emit(page.list.item(0))
            self.assertTrue(asked[0].live and asked[0].page_url.startswith("http://live.example/stream"))
            page = tv.TvPage(LOG, "categories/music")
            self.assertEqual((page.group.currentText(), page.path), ("Music", "categories/music"))
            page.kind.setCurrentIndex(page.kind.findData("languages"))
            self.assertIn(page.group.currentData(), tv.LISTS["languages"])
            self.wait(lambda: not worker_threads.running())
        self.assertIn(tv.TvPage(LOG, "gone/nowhere").group.currentData(), tv.LISTS["countries"])

    @unittest.skipUnless(FFMPEG, "needs FFmpeg")
    def test_live_channel(self) -> None:
        folder, at = self.serve()
        # Two qualities, the small one first, as channels often list them.
        subprocess.run([FFMPEG, "-y", "-nostdin", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=640x360:r=25:d=3",
                        "-f", "lavfi", "-i", "sine=d=3", "-filter_complex", "[0:v]split[a][b];[a]scale=320:180[small]",
                        "-map", "[small]", "-map", "1:a", "-map", "[b]", "-map", "1:a", "-c:v", "libx264", "-pix_fmt", "yuv420p",
                        "-g", "25", "-c:a", "aac", "-hls_time", "1", "-hls_list_size", "0", "-master_pl_name", "tv.m3u8",
                        "-var_stream_map", "v:0,a:0 v:1,a:1", "quality_%v.m3u8"], check=True, cwd=folder)
        # With an equalizer on, a song would have a changed version made of all of it, which a channel has no end to.
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG, equalizer="6,0,0,0,6")
        self.addCleanup(window.shutdown)
        channel = PlayItem(title="Channel", page_url=f"{at}/tv.m3u8", live=True)
        window.play_items([channel, PlayItem(title="Song", page_url="https://example.invalid/song")])
        self.assertEqual(window.art.message, "Connecting to the channel…")
        self.wait(lambda: window.player.playbackState() == PLAYING and window.stack.currentWidget() is window.video)
        self.wait(lambda: window.video.videoSink().videoFrame().size().height() == 360)
        self.assertIsNone(window._karaoke_maker)
        self.assertEqual(window.length_label.text(), "Live")
        self.assertTrue(window.download_btn.isHidden())
        # When it stops, the player says so and stays there, and Play connects again.
        self.wait(lambda: window.art.message == player.OFF_AIR)
        window._skip_broken()
        self.assertIs(window.current, channel)
        window.play()
        self.wait(lambda: window.player.playbackState() == PLAYING)

        gone = PlayItem(title="Gone", page_url=f"{at}/gone.m3u8", live=True)
        window.play_items([gone])
        self.wait(lambda: window.art.message_is_error)
        for _ in range(20):
            self.app.processEvents()
        self.assertEqual((window.art.message, window.current), (player.OFF_AIR, gone))
        self.assertEqual(window.items, [gone, window.items[1]], "the channel before it left the queue")

    @unittest.skipUnless(FFMPEG, "needs FFmpeg")
    def test_channel_paused_and_lost(self) -> None:
        folder, at = self.serve()
        subprocess.run([FFMPEG, "-y", "-nostdin", "-v", "error", "-f", "lavfi", "-i", "sine=d=3", "song.wav"], check=True, cwd=folder)
        # Sent as it is made, and only its last three seconds are kept, as a real channel is.
        sender = subprocess.Popen([FFMPEG, "-y", "-nostdin", "-v", "error", "-re", "-f", "lavfi", "-i", "testsrc=s=320x180:r=25",
                                   "-re", "-f", "lavfi", "-i", "sine", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                                   "-g", "25", "-c:a", "aac", "-t", "120", "-f", "hls", "-hls_time", "1", "-hls_list_size", "3",
                                   "-hls_flags", "delete_segments", "tv.m3u8"], cwd=folder)
        self.addCleanup(sender.wait)
        self.addCleanup(sender.kill)
        self.addCleanup(setattr, QuietHandler, "down", False)
        self.wait(lambda: os.path.exists(os.path.join(folder, "tv2.ts")))
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG)
        self.addCleanup(window.shutdown)

        def on_air() -> bool:
            return window.player.playbackState() == PLAYING and window.stack.currentWidget() is window.video

        song = PlayItem(title="Song", path=os.path.join(folder, "song.wav"))
        channel = PlayItem(title="Channel", page_url=f"{at}/tv.m3u8", live=True)
        window.set_speed(2.0)
        window.play_items([song, channel])
        window.next()
        self.wait(on_air)
        self.assertEqual(window.player.playbackRate(), 1.0, "a channel can't run ahead of itself")
        self.assertTrue(window.speed_btn.isHidden())
        self.assertFalse(window.back_btn.isEnabled() or window.fwd_btn.isEnabled())

        window.pause()
        window.play()
        self.assertEqual(window.art.message, "Connecting to the channel…", "joined where it is now, not where it was")
        self.wait(on_air)

        window._stall_timer.start(1)
        self.wait(lambda: window.art.message == "Connecting to the channel…")       # its picture stopped moving
        window._stall_timer.setInterval(10_000)
        self.wait(lambda: window.player.position() > 5500, 40)
        QuietHandler.down = True
        self.wait(lambda: window.art.message.startswith("Connection lost"))
        QuietHandler.down = False
        self.wait(on_air)

        window._rejoins_left = 1
        window._error(player.QMediaPlayer.Error.NetworkError, "lost again")
        self.assertTrue(window._rejoin_timer.isActive())
        window.close()
        self.assertFalse(window._rejoin_timer.isActive(), "nothing starts behind a closed window")
        window.play()
        window.close()
        self.assertTrue(window.player.source().isEmpty(), "nor does a channel that was still connecting")

        window.play()
        self.wait(lambda: on_air() and window.player.position() > 3500)
        window.previous()
        self.assertEqual((window.current, window.items), (song, [song]), "back to the song, and the channel is not left behind it")
        self.assertEqual(window.player.playbackRate(), 2.0)
        self.assertFalse(window.speed_btn.isHidden())

    def test_closed_while_looking_up(self) -> None:
        window = player.PlayerWindow(LOG, volume=0)
        self.addCleanup(window.shutdown)
        with patch.object(player, "resolve_stream", lambda *_args: {"video_url": "http://127.0.0.1:9/x", "audio_url": "", "has_video": True}):
            window.play_items([PlayItem(title="Song", page_url="https://example.invalid/song")])
            window.close()
            self.wait(lambda: not worker_threads.running())
            self.app.processEvents()
        self.assertTrue(window.player.source().isEmpty(), "a song still being looked up doesn't start behind a closed window")

    @unittest.skipUnless(FFMPEG, "needs FFmpeg")
    def test_channel_without_a_picture(self) -> None:
        folder, at = self.serve()
        subprocess.run([FFMPEG, "-y", "-nostdin", "-v", "error", "-f", "lavfi", "-i", "sine=d=6", "-c:a", "aac",
                        "-hls_list_size", "0", "radio.m3u8"], check=True, cwd=folder)
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG)
        self.addCleanup(window.shutdown)
        window.play_items([PlayItem(title="Radio", page_url=f"{at}/radio.m3u8", live=True)])
        self.wait(lambda: window.player.position() > 500)
        self.assertEqual((window.art.message, window.art.message_is_error), ("This channel has sound only.", False))


if __name__ == "__main__":
    unittest.main()
