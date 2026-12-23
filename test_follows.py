"""Checks for clips and for what counts as a new upload. Run: python test_follows.py"""
import logging
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from queue import Queue
from urllib.parse import quote

from downloader import DownloadConfig, DownloadJob, DownloadManager, PlaylistEntry, clip_label, clip_seconds
from follows import CHANNEL_LOOK, Follow, Upload, load, newest


def test_clip_times() -> None:
    assert [clip_seconds(t) for t in ("90", "1:30", "1:02:03", " 0:05 ")] == [90, 90, 3723, 5]
    assert all(clip_seconds(t) is None for t in ("", "1:75", "a", "-5", "1:2:3:4", "1.5"))
    assert clip_label((30, 3723)) == "0:30–1:02:03"


def test_clip_options() -> None:
    manager = DownloadManager(Queue(), logging.getLogger("test"))
    folder = Path(tempfile.gettempdir())
    config = DownloadConfig(output_dir=folder)
    url = "https://www.youtube.com/watch?v=aaaaaaaaaaa"
    clip = manager._options(DownloadJob(1, url, clip=(30, 42)), config, folder, False)
    assert clip["download_ranges"](None, None) == [{"start_time": 30, "end_time": 42}]
    assert clip["force_keyframes_at_cuts"] and "external_downloader" not in clip
    assert clip["outtmpl"].endswith("s [%(id)s] (0.30-0.42).%(ext)s")
    whole = manager._options(DownloadJob(2, url), config, folder, False)
    assert "download_ranges" not in whole and whole["outtmpl"].endswith("s [%(id)s].%(ext)s")


def test_new_uploads() -> None:
    def entry(name: str, watchable: bool = True) -> PlaylistEntry:
        return PlaylistEntry(url=name, title=name, watchable=watchable)

    follow = Follow("c", "Channel")
    follow.update([entry("b"), entry("a")])
    follow.news = []
    assert follow.update([entry("b"), entry("a")]) == []
    # A premiere is only news once it can be watched.
    assert follow.update([entry("d", False), entry("c"), entry("b")]) == [Upload("c", "c")]
    assert [u.url for u in follow.update([entry("d"), entry("c")])] == ["d"]
    assert [u.url for u in follow.news] == ["d", "c"]


def test_looks_back_to_the_last_known_upload() -> None:
    channel = "https://www.youtube.com/@someone/videos"
    uploads = [PlaylistEntry(url=str(n)) for n in range(300, 0, -1)]
    asked: list[int] = []

    def read(limit: int) -> list[PlaylistEntry]:
        asked.append(limit)
        return uploads[:limit or None]

    def found(seen: list[str], url: str = channel) -> int:
        asked.clear()
        return len(newest(url, seen, read))

    assert found(["299"]) == CHANNEL_LOOK and asked == [CHANNEL_LOOK]
    assert found(["250", "249"]) == 50              # 250 is known; 248 and older are old, though never seen
    assert found(["gone"]) == CHANNEL_LOOK          # nothing to go by: not 200 old ones as news
    assert found([]) == CHANNEL_LOOK and asked == [CHANNEL_LOOK]
    assert found(["299"], "https://www.youtube.com/playlist?list=PLx") == 300


def test_broken_store() -> None:
    path = Path(tempfile.mkdtemp()) / "following.json"
    assert load(path) == []
    path.write_text('[{"url": 1}]', encoding="utf-8")
    assert load(path) == []


def test_names_leave_out_labels() -> None:
    class Clip(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            self.send_response(200)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Content-Length", "4000")
            self.end_headers()
            self.wfile.write(b"x" * 4000)

        def log_message(self, *_args: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Clip)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    folder = Path(tempfile.mkdtemp())
    config = DownloadConfig(output_dir=folder, video_codec="any", request_pause=0)

    def download(title: str = "Adele - Hello (Official Video)") -> tuple[str, str]:
        manager = DownloadManager(Queue(), logging.getLogger("test"))
        job = DownloadJob(1, f"http://127.0.0.1:{server.server_port}/{quote(title)}.mp4")
        return manager._attempt(job, config, False, {}), job.output_path

    try:
        assert download()[0] == "completed"
        saved, = folder.iterdir()
        assert saved.name.startswith("Adele - Hello ["), saved.name
        assert download() == ("skipped", str(saved))
        # One saved under its longer name before is not downloaded again.
        before = saved.rename(folder / saved.name.replace("Hello", "Hello (Official Video)"))
        assert download() == ("skipped", str(before))
        assert list(folder.iterdir()) == [before]
        # Nor is one whose long title was not shortened then.
        name = "Long " * 32 + "(Official Video)"
        assert download(name)[0] == "completed"
        short, = set(folder.iterdir()) - {before}
        assert "Official" not in short.name and len(short.name) < len(name), short.name
        whole = short.rename(folder / f"{name} {short.name[short.name.rindex('['):]}")
        assert download(name) == ("skipped", str(whole))
    finally:
        server.shutdown()


if __name__ == "__main__":
    for name, test in list(globals().items()):
        if name.startswith("test_"):
            test()
            print("ok", name)
