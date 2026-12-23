"""Checks the download queue, what gets saved, and starting the app twice. Run: python -m unittest test_queue"""

import functools
import http.server
import json
import logging
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from queue import Queue
from types import SimpleNamespace
from unittest import mock

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtCore import QMimeData, QPoint, Qt, QUrl
from PySide6.QtGui import QDropEvent
from PySide6.QtNetwork import QLocalServer
from PySide6.QtWidgets import QApplication, QMessageBox

import app
import app_update
import downloader
import fallback
import player
import song_info
from downloader import DownloadConfig, DownloadJob, DownloadManager, PlaylistEntry, expand_playlist, find_ffmpeg
from follows import Upload
from media_files import PlayItem, file_title, title_room

FFMPEG = find_ffmpeg()
LOG = logging.getLogger("test")
SITE = "https://example.com/"
SECOND_COPY = """
import sys, pathlib, app
from PySide6.QtCore import QCoreApplication
qt = QCoreApplication([])
app.APP_DIR = pathlib.Path(sys.argv[1])
sys.exit(not app.hand_over(sys.argv[2:]))
"""


class Base(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.app = QApplication.instance() or QApplication([])

    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(folder.cleanup)
        self.dir = Path(folder.name)

    def patch(self, target, name: str, value) -> None:
        patcher = mock.patch.object(target, name, value)
        patcher.start()
        self.addCleanup(patcher.stop)

    def wait(self, until) -> None:
        deadline = time.monotonic() + 20
        while not until():
            self.assertLess(time.monotonic(), deadline, "timed out")
            self.app.processEvents()
            time.sleep(0.01)


class WindowTest(Base):
    """The main window, with a stand-in for the download itself and none of the user's files."""

    def setUp(self) -> None:
        super().setUp()
        for name in ("SETTINGS_FILE", "FOLLOWS_FILE", "LOG_FILE", "HISTORY_FILE", "CRASH_FILE"):
            self.patch(app, name, self.dir / getattr(app, name).name)
        self.patch(app, "APP_DIR", self.dir)
        self.patch(app, "setup_logger", lambda: LOG)
        self.patch(app.MainWindow, "_startup_update_checks", lambda _self: None)
        for box in ("information", "warning", "critical"):
            self.patch(QMessageBox, box, mock.Mock())
        self.patch(QMessageBox, "question", lambda *a, **k: QMessageBox.StandardButton.Yes)
        self.ran: list[str] = []
        self.broken = ""                    # the link that fails
        self.hold = threading.Event()       # downloads wait for this
        self.addCleanup(self.hold.set)
        test = self

        def download(manager, job, _config) -> None:
            manager._status(job, "Downloading")
            test.ran.append(job.url)
            test.hold.wait(20)
            manager._status(job, "Failed" if job.url == test.broken else "Completed")

        self.patch(DownloadManager, "_download_one", download)
        self.window = app.MainWindow()
        self.window.output_edit.setText(str(self.dir / "out"))
        self.window.workers_spin.setValue(1)
        self.addCleanup(self.window.deleteLater)

    def links(self, *names: str, between: str = "\n") -> None:
        self.window.direct_edit.setPlainText(between.join(SITE + name for name in names))
        self.window._reload_links()

    def finish(self) -> None:
        self.hold.set()
        self.wait(lambda: not self.window.manager.active and self.window.events.empty())

    def test_start_twice(self) -> None:
        self.links("a", "b", "c")
        self.window._start()
        self.wait(lambda: self.ran)
        self.window._start()
        self.finish()
        self.assertEqual(self.ran, [SITE + "a", SITE + "b", SITE + "c"])
        QMessageBox.information.assert_not_called()

    def test_removed_link_is_not_downloaded(self) -> None:
        self.links("a", "b", "c")
        self.window._start()
        self.wait(lambda: self.ran)
        self.links("c")                     # a is running, so it stays; b is not
        self.assertEqual([job.url for job in self.window.jobs], [SITE + "c", SITE + "a"])
        self.finish()
        self.assertEqual(self.ran, [SITE + "a", SITE + "c"])

    def test_playlist_is_read_again_after_a_failure(self) -> None:
        self.hold.set()
        self.broken = "https://www.youtube.com/playlist?list=PLx"
        self.patch(app, "expand_playlist", mock.Mock(side_effect=[
            RuntimeError("offline"), [PlaylistEntry(url=SITE + "one"), PlaylistEntry(url=SITE + "two")]]))
        self.window.direct_edit.setPlainText(self.broken)
        for expected in ([self.broken], [self.broken, SITE + "one", SITE + "two"]):
            self.window._start()
            self.wait(lambda: self.ran == expected)
            self.finish()

    def test_history(self) -> None:
        def saved() -> list[str]:
            return [entry["url"] for entry in json.loads(app.HISTORY_FILE.read_text(encoding="utf-8"))]

        self.hold.set()
        self.window.incognito_check.setChecked(True)
        self.links("private")
        self.window._start()
        self.finish()
        self.window.incognito_check.setChecked(False)
        self.links("private", "public")
        self.window._start()
        self.finish()
        self.wait(app.HISTORY_FILE.is_file)
        self.assertEqual(saved(), [SITE + "public"])
        self.window._clear_history()
        self.window._shutdown()
        self.assertEqual(saved(), [])

    def test_finishing_while_the_app_closes_is_recorded(self) -> None:
        self.links("a")
        self.window._poll.stop()
        self.window.manager._status(self.window.jobs[0], "Completed")
        self.window._shutdown()
        self.assertIn(SITE + "a", app.HISTORY_FILE.read_text(encoding="utf-8"))

    def test_clear_finished(self) -> None:
        self.hold.set()
        file = self.dir / "links.txt"
        file.write_text(SITE + "file", encoding="utf-8-sig")       # as Notepad may save it
        self.window._use_links_file(str(file))
        self.links("a", "b", between=" ")
        self.assertEqual({job.status for job in self.window.jobs}, {"Queued"})
        self.window._start()
        self.finish()
        self.links("a", "b", "new", between=" ")
        self.window._clear_finished()
        self.window._reload_links()
        self.assertEqual([job.url for job in self.window.jobs], [SITE + "new"])
        self.window._use_links_file(str(file))                     # chosen again: wanted again
        self.window._reload_links()
        self.assertEqual([job.url for job in self.window.jobs], [SITE + "file", SITE + "new"])

    def test_dropped_files(self) -> None:
        def drop(path: Path) -> None:
            mime = QMimeData()
            mime.setUrls([QUrl.fromLocalFile(str(path))])
            self.window.dropEvent(QDropEvent(QPoint(5, 5), Qt.DropAction.CopyAction, mime,
                                             Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier))

        for name in ("video.mp4", "links.TXT"):
            (self.dir / name).write_text(SITE + name, encoding="utf-8")
            drop(self.dir / name)
            self.assertEqual([job.url for job in self.window.jobs], [SITE + name] if name == "links.TXT" else [])

    def test_video_in_two_playlists(self) -> None:
        links = [f"https://www.youtube.com/playlist?list=PL{name}" for name in "AB"]
        for url in links:
            self.window._expanded[url] = [PlaylistEntry(url=SITE + "both", playlist_title=url[-1], playlist_url=url)]
        self.window.direct_edit.setPlainText("\n".join(links))
        self.window.playlist_folder_check.setChecked(False)
        self.window._reload_links()
        self.assertEqual(len(self.window.jobs), 1)              # one file, so one download
        self.window.playlist_folder_check.setChecked(True)
        self.window._reload_links()
        self.window._start()
        self.wait(lambda: self.ran)
        before = [(job.job_id, job.playlist_title) for job in self.window.jobs]
        self.assertEqual([title for _id, title in before], ["A", "B"])
        self.window._reload_links()
        self.assertEqual([(job.job_id, job.playlist_title) for job in self.window.jobs], before)
        self.finish()
        self.assertEqual(self.ran, [SITE + "both"] * 2)
        self.window._remove_jobs(self.window.jobs[:1])
        self.window._reload_links()
        self.assertEqual([job.playlist_title for job in self.window.jobs], ["B"])

    def test_followed_upload_that_is_also_in_a_playlist(self) -> None:
        self.patch(app, "find_ffmpeg", lambda *_args: "ffmpeg")
        link = "https://www.youtube.com/playlist?list=PLA"
        self.window._expanded[link] = [PlaylistEntry(url=SITE + "both", playlist_title="A", playlist_url=link)]
        self.window.direct_edit.setPlainText(link)
        self.window.playlist_folder_check.setChecked(True)
        self.window._download_uploads([("Channel", Upload(SITE + "both", "Both"))], True)
        self.finish()
        self.assertEqual(self.ran, [SITE + "both"])         # the playlist waits for Start
        self.assertEqual([(job.playlist_title, job.status) for job in self.window.jobs],
                         [("A", "Queued"), ("Channel", "Completed")])

    def test_missing_links_file_is_told_once(self) -> None:
        self.window._use_links_file(str(self.dir / "gone.txt"))
        self.window._reload_links()
        QMessageBox.critical.assert_not_called()
        self.assertIn("Cannot read links file", self.window.status_label.text())
        self.window._start()
        QMessageBox.critical.assert_called_once()
        QMessageBox.information.assert_not_called()
        self.links("a")
        self.hold.set()
        self.window._start()                # the other links still go ahead
        self.finish()
        self.assertEqual(self.ran, [SITE + "a"])
        self.assertEqual(QMessageBox.critical.call_count, 2)

    def test_spotify_limit_is_told(self) -> None:
        url = "https://open.spotify.com/playlist/x"
        for count, told in ((99, False), (100, True)):
            songs = [PlaylistEntry(url=f"ytsearch1:{i}", title=str(i)) for i in range(count)]
            self.links()
            self.window._playlists_expanded({url: songs}, [], False)
            self.assertEqual("first 100 songs" in self.window.status_label.text(), told, count)

    def test_half_written_settings(self) -> None:
        file = self.dir / "settings.json"
        app.save_text(file, "old")
        with mock.patch.object(os, "fsync", side_effect=OSError("disk full")), self.assertRaises(OSError):
            app.save_text(file, "new")
        self.assertEqual(file.read_text(encoding="utf-8"), "old")

    def test_second_copy_hands_over(self) -> None:
        self.assertFalse(app.hand_over([]))
        server = QLocalServer(self.app)
        self.assertTrue(server.listen(app.instance_name()))
        self.window.answer(server)
        self.patch(self.window, "play", mock.Mock())
        song = self.dir / "Song [dQw4w9WgXcQ].mp3"
        song.write_bytes(b"x")
        for files in ([str(song)], []):
            self.window.hide()
            second = subprocess.Popen([sys.executable, "-c", SECOND_COPY, str(self.dir), *files], cwd=Path(app.__file__).parent)
            self.wait(lambda: second.poll() is not None)
            self.assertEqual(second.returncode, 0)
            self.assertEqual(self.window.isVisible(), not files)
        self.assertEqual([item.title for item in self.window.play.call_args.args[0]], ["Song"])
        self.window._shutdown()
        self.assertFalse(app.hand_over([]))         # nothing to hand over to any more


class PlayerTest(Base):
    def test_skips_what_will_not_play(self) -> None:
        window = player.PlayerWindow(LOG, volume=0, ffmpeg_locator=lambda: FFMPEG)
        self.addCleanup(window.shutdown)
        window._skip_timer.setInterval(0)
        gone = [PlayItem(title=str(i), path=str(self.dir / f"{i}.mp3")) for i in range(5)]
        window.play_items(gone, replace=True)
        self.wait(lambda: window.current is gone[2] and not window._skip_timer.isActive())
        self.assertTrue(window.art.message_is_error)


class SavingTest(Base):
    """The real yt-dlp, on files from a small local web server."""

    @unittest.skipUnless(FFMPEG and downloader.yt_dlp, "needs FFmpeg and yt-dlp")
    def test_what_is_saved(self) -> None:
        for name in "ab":
            (self.dir / "site" / name).mkdir(parents=True)
            subprocess.run([FFMPEG, "-y", "-nostdin", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=64x64:d=1",
                            "-f", "lavfi", "-i", "sine=d=1", "-shortest", str(self.dir / "site" / name / "Intro.mp4")], check=True)

        class Quiet(http.server.SimpleHTTPRequestHandler):
            def log_message(self, *_args) -> None:
                pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=str(self.dir / "site")))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        self.patch(song_info, "cover", lambda *a, **k: None)
        out = self.dir / "out"

        def save(name: str, audio: str = "") -> str:
            manager = DownloadManager(Queue(), LOG)
            job = DownloadJob(1, f"http://127.0.0.1:{server.server_port}/{name}/Intro.mp4")
            manager._download_one(job, DownloadConfig(output_dir=out, audio_format=audio, ffmpeg_path=FFMPEG))
            self.assertEqual(job.error, "")
            return job.status

        self.assertEqual([save("a"), save("b"), save("a")], ["Completed", "Completed", "Skipped"])
        videos = sorted(out.glob("*.mp4"))
        self.assertEqual([file_title(str(path)) for path in videos], ["Intro", "Intro"])
        self.assertEqual([save("a", "mp3"), save("a", "mp3")], ["Completed", "Skipped"])
        # The song is made from the saved video, which must still be there.
        self.assertEqual(len(list(out.glob("*.mp3"))), 1)
        self.assertEqual(sorted(out.glob("*.mp4")), videos)

    @unittest.skipUnless(downloader.yt_dlp, "needs yt-dlp")
    def test_long_titles_fit_and_both_downloaders_agree(self) -> None:
        manager, config = DownloadManager(Queue(), LOG), DownloadConfig(output_dir=self.dir)
        for folder in (self.dir, self.dir / ("p" * 120)):
            for title in ("Short", "Long title " * 30, "\U0001f3b5" * 100):
                options = manager._options(DownloadJob(1, SITE), config, folder, False)
                with downloader.yt_dlp.YoutubeDL({"outtmpl": options["outtmpl"], "windowsfilenames": True}) as ydl:
                    path = Path(ydl.prepare_filename({"title": title, "id": "dQw4w9WgXcQ", "ext": "mp4"}))
                self.assertLess(len(str(path)) + len(".f137.mp4.part.aria2"), 260)
                backup = fallback.safe_filename(title)[:title_room(folder)]
                self.assertEqual(path.name, f"{backup} [dQw4w9WgXcQ].mp4")

    def test_unreadable_playlist_is_an_error(self) -> None:
        with mock.patch.object(downloader.yt_dlp.YoutubeDL, "extract_info", return_value=None), \
                self.assertRaises(RuntimeError):
            expand_playlist("https://example.com/list", LOG)

    def test_backup_leaves_no_half_song(self) -> None:
        def stream_to(output_path: str, filename: str, **_options) -> str:
            path = Path(output_path) / filename
            path.write_bytes(b"x")
            return str(path)

        def ffmpeg(_ffmpeg: str, args: list[str], _cancel) -> None:
            Path(args[-1]).write_bytes(b"half")
            raise fallback.Cancelled()

        audio = SimpleNamespace(filesize=1, subtype="m4a", audio_codec="mp4a", codecs=["mp4a"], download=stream_to)
        video = SimpleNamespace(title="Song", video_id="dQw4w9WgXcQ", thumbnail_url="", streams=[audio])
        self.patch(fallback, "YouTube", lambda *a, **k: video)
        self.patch(fallback, "_pick_audio", lambda *a, **k: audio)
        self.patch(fallback, "_ffmpeg", ffmpeg)
        with self.assertRaises(fallback.Cancelled):
            fallback.download("https://youtu.be/dQw4w9WgXcQ", self.dir, audio_format="mp3", ffmpeg="ffmpeg",
                              cancel=threading.Event())
        self.assertEqual(list(self.dir.iterdir()), [])


class UpdateTest(unittest.TestCase):
    def test_new_version_starts_on_its_own(self) -> None:
        # PyInstaller's exe refuses to start as a child of another version without this.
        with mock.patch.object(app_update.subprocess, "Popen") as popen:
            app_update.install(Path("VideoBatchDownloader-setup.exe"))
        self.assertEqual(popen.call_args.kwargs["env"]["PYINSTALLER_RESET_ENVIRONMENT"], "1")


if __name__ == "__main__":
    unittest.main()
