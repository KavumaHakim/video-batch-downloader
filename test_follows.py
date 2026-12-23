"""Checks for clips and for what counts as a new upload. Run: python test_follows.py"""
import logging
import tempfile
from pathlib import Path
from queue import Queue

from downloader import DownloadConfig, DownloadJob, DownloadManager, PlaylistEntry, clip_label, clip_seconds
from follows import Follow, Upload, load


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
    assert clip["outtmpl"].endswith("%(title)s [%(id)s] (0.30-0.42).%(ext)s")
    whole = manager._options(DownloadJob(2, url), config, folder, False)
    assert "download_ranges" not in whole and whole["outtmpl"].endswith("%(title)s [%(id)s].%(ext)s")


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


def test_broken_store() -> None:
    path = Path(tempfile.mkdtemp()) / "following.json"
    assert load(path) == []
    path.write_text('[{"url": 1}]', encoding="utf-8")
    assert load(path) == []


if __name__ == "__main__":
    for name, test in list(globals().items()):
        if name.startswith("test_"):
            test()
            print("ok", name)
