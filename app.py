"""PySide6 front end for batch video downloads."""

from __future__ import annotations

import ctypes
import datetime
import faulthandler
import gc
import hashlib
import json
import logging
import math
import os
import re
import sys
import threading
from collections import Counter
from logging.handlers import RotatingFileHandler
from pathlib import Path
from queue import Empty, Queue
from typing import Any
from urllib.parse import urlparse

from PySide6.QtCore import QEvent, QModelIndex, QObject, QSize, QStandardPaths, Qt, QThread, QTimer, QUrl, Signal
from PySide6.QtGui import (
    QAction, QCloseEvent, QDesktopServices, QDragEnterEvent, QDropEvent, QIcon,
)
from PySide6.QtNetwork import QLocalServer, QLocalSocket, QSslSocket
from PySide6.QtWidgets import (
    QApplication, QBoxLayout, QCheckBox, QComboBox, QDialog, QFileDialog, QFrame, QHBoxLayout,
    QLabel, QLineEdit, QListWidgetItem, QMainWindow, QMenu, QMessageBox, QPlainTextEdit,
    QProgressBar, QPushButton, QDoubleSpinBox, QProgressDialog, QScrollArea, QSpinBox, QStyle, QSystemTrayIcon, QTabWidget, QVBoxLayout, QWidget,
)

from downloader import (
    AUDIO_FORMATS, DEFAULT_SUBTITLE_LANGS, DEFAULT_VIDEO_CODEC, EMBED_SUBTITLE_MODES, LOSSLESS_AUDIO, YT_DLP_IMPORT_ERROR,
    DownloadConfig, DownloadJob, DownloadManager, PlaylistEntry, clean_error, clip_label, clip_seconds, clip_time,
    expand_playlist, drop_unresolvable_path_entries, find_ffmpeg, is_search_query, looks_like_playlist, subtitle_languages, yt_dlp,
)
import app_update
import fallback
import ffmpeg_setup
import worker_threads
import ytdlp_update
import theme
from cards import Card, CardGrid, CardList, Images, RowDelegate
from follows import FollowingPage
from guide import GuidePage
from media_files import PlayItem, file_title, is_playable
from search import MAX_RESULTS, SEARCH_SITES, SearchResult, format_duration, format_views, search_videos
from tv import TvPage
from version import APP_VERSION
from spotify import DEFAULT_MATCH_SOURCE, MATCH_SOURCES, MAX_LISTED, SpotifyError, looks_like_spotify, spotify_tracks


FROZEN = bool(getattr(sys, "frozen", False))
# Bundled read-only assets live in the PyInstaller extraction dir; user data sits next to the exe.
BUNDLE_DIR = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
APP_DIR = Path(sys.executable).resolve().parent if FROZEN else Path(__file__).resolve().parent
SETTINGS_FILE = APP_DIR / "settings.json"
FOLLOWS_FILE = APP_DIR / "following.json"
LOG_FILE = APP_DIR / "download.log"
HISTORY_FILE = APP_DIR / "download_history.json"
CRASH_FILE = APP_DIR / "crash.log"
ICON_ICO = BUNDLE_DIR / "assets" / "app_icon.ico"
ICON_PNG = BUNDLE_DIR / "assets" / "app_icon.png"
UI_ASSETS = BUNDLE_DIR / "assets" / "ui"

# The window opens at most this big, and at most this much of the screen,
# so it is tall for the queue without covering the whole display.
WINDOW_SIZE = QSize(1280, 1000)
WINDOW_FILL = 0.92
HISTORY_TAB = 2
EMPTY_QUEUE = 'Paste a link above to get started. New here? <a href="Guide">See how it works</a>'
# Most events a single poll may handle, so a busy batch cannot starve repaints.
EVENTS_PER_TICK = 500
# Entries kept on disk and in the History table. A few long playlists would
# otherwise grow the file without limit, and every redraw with it.
HISTORY_LIMIT = 2000

QUEUE_FILTERS = ("All", "Active", "Done", "Failed")
TERMINAL = {"Completed", "Failed", "Cancelled", "Skipped"}
RETRYABLE = {"Failed", "Cancelled"}
# What a card says of a download, and the colour that goes with it.
STATUS_TAGS = {
    "Completed": ("Saved", "ok"), "Skipped": ("Already saved", "ok"), "Failed": ("Didn’t finish", "bad"),
    "Cancelled": ("Cancelled", "warn"), "Waiting": ("Waiting", "warn"), "Invalid": ("Not a link", "bad"),
    "Queued": ("In line", ""), "Downloading": ("Starting", ""),
}
FILTER_NAMES = {"All": "All", "Active": "On the way", "Done": "Saved", "Failed": "Needs a look"}
# The side menu: a tab's name, and its icon in Windows' icon font.
NAV = (("Downloads", 0xE896), ("Search", 0xE721), ("Live TV", 0xE7F4), ("Following", 0xEB51), ("History", 0xE81C),
       ("Guide", 0xE82D), ("Settings", 0xE713))

# Hostname fragment -> what to call it on a card.
SOURCE_NAMES: list[tuple[str, str]] = [
    ("youtube.com", "YouTube"), ("youtu.be", "YouTube"), ("instagram.com", "Instagram"),
    ("tiktok.com", "TikTok"), ("twitter.com", "X"), ("x.com", "X"), ("facebook.com", "Facebook"),
    ("soundcloud.com", "SoundCloud"), ("vimeo.com", "Vimeo"), ("bilibili.com", "Bilibili"),
    ("twitch.tv", "Twitch"), ("reddit.com", "Reddit"), ("dailymotion.com", "Dailymotion"),
    ("spotify.com", "Spotify"),
]


def source_label(url: str) -> str:
    """A short, friendly name for where a download comes from."""
    if is_search_query(url):
        prefix = url.split(":", 1)[0].lower()
        return "SoundCloud match" if prefix.startswith("scsearch") else "YouTube match"
    host = urlparse(url).netloc.lower()
    if not host:
        return "Link"
    for fragment, name in SOURCE_NAMES:
        if fragment in host:
            return name
    return host[4:] if host.startswith("www.") else host

# Combo label -> DownloadConfig.audio_format ("" keeps the video pipeline).
FORMAT_CHOICES: list[tuple[str, str]] = [
    ("Video (MP4)", ""),
    ("Audio: MP3", "mp3"),
    ("Audio: M4A", "m4a"),
    ("Audio: Opus", "opus"),
    ("Audio: FLAC", "flac"),
    ("Audio: WAV", "wav"),
]
AUDIO_BITRATES = ["320", "256", "192", "128", "96"]

# Combo label -> DownloadConfig.video_codec, with the note shown beside it.
VIDEO_CODEC_CHOICES: list[tuple[str, str, str]] = [
    ("H.264", "h264", "Plays on every PC and phone. YouTube offers it up to 1080p. Other videos are converted to it."),
    ("Best quality (any codec)", "any",
     "Highest resolution the site has, usually VP9 or AV1. Some PCs show those as a black screen."),
    ("VP9", "vp9", "Smaller files, up to 4K. Needs a graphics card that decodes VP9."),
    ("AV1", "av1", "Smallest files, up to 8K. Needs a recent graphics card that decodes AV1."),
]

# Combo label -> DownloadConfig.subtitle_mode ("" leaves subtitles alone).
SUBTITLE_CHOICES: list[tuple[str, str]] = [
    ("No subtitles", ""),
    ("Save as .srt file", "file"),
    ("Embed in the video", "embed"),
    ("Embed and keep the file", "both"),
]


_CRASH_HANDLE = None    # kept alive: faulthandler writes to it as the process dies


def enable_crash_log() -> None:
    """Leave a Python traceback behind when the process dies hard.

    A crash inside the interpreter gives Windows nothing but an address, which
    says nothing about what the app was doing. faulthandler writes the stack of
    every thread into crash.log instead, which is the difference between a
    report that can be acted on and one that cannot.
    """
    global _CRASH_HANDLE
    try:
        _CRASH_HANDLE = open(CRASH_FILE, "a", encoding="utf-8", buffering=1)
        _CRASH_HANDLE.write(
            f"\n===== started {datetime.datetime.now().isoformat(timespec='seconds')} =====\n")
        faulthandler.enable(file=_CRASH_HANDLE, all_threads=True)
    except OSError:
        pass            # a read-only folder must not stop the app starting


class GuiThreadCollector(QObject):
    """Run Python's cycle collector on the GUI thread, and only there.

    Left to itself, the collector runs on whichever thread happens to be
    allocating, which during a batch is usually a yt-dlp worker. It then walks
    and frees Qt wrappers while the GUI thread is inside a Qt call that let go
    of the GIL, such as painting a card. That is an access violation, and
    crash.log showed exactly that every time: a worker "Garbage-collecting"
    while the main thread painted, most often while scrolling a running batch.
    Collecting from a timer here means it can never overlap Qt's own work.
    """

    INTERVAL_MS = 100       # short, so each collection has little to do

    def __init__(self, parent: QObject) -> None:
        super().__init__(parent)
        self._threshold = max(1, gc.get_threshold()[0])
        gc.disable()
        self._timer = QTimer(self)
        self._timer.setInterval(self.INTERVAL_MS)
        self._timer.timeout.connect(self._collect)
        self._timer.start()

    def _collect(self) -> None:
        # The same trigger the interpreter uses: enough new container objects.
        # Generation 1 is the young objects plus a slice of the old ones, so
        # long-lived garbage is still reclaimed over time.
        if gc.get_count()[0] >= self._threshold:
            gc.collect(1)


def log_thread_exceptions(logger: logging.Logger) -> None:
    """Record exceptions that escape a thread or the event loop."""
    def thread_hook(args: threading.ExceptHookArgs) -> None:
        logger.error("Unhandled error in thread %s", getattr(args.thread, "name", "?"),
                     exc_info=(args.exc_type, args.exc_value, args.exc_traceback))
    threading.excepthook = thread_hook

    previous = sys.excepthook

    def hook(exc_type: Any, value: Any, tb: Any) -> None:
        logger.error("Unhandled error", exc_info=(exc_type, value, tb))
        previous(exc_type, value, tb)
    sys.excepthook = hook


def setup_logger() -> logging.Logger:
    logger = logging.getLogger("video_batch_downloader")
    logger.setLevel(logging.INFO)
    if not logger.handlers:
        try:
            handler: logging.Handler = RotatingFileHandler(LOG_FILE, maxBytes=1_000_000, backupCount=1, encoding="utf-8")
        except OSError:
            # A read-only or locked folder must not stop the app starting;
            # the log is lost, the app is not.
            handler = logging.NullHandler()
        handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(message)s"))
        logger.addHandler(handler)
    return logger


# The type each saved setting must have. A value of any other type (a hand
# edit, a file cut short by a hard kill) is dropped and its default used, so a
# bad settings.json can never stop the window opening.
_SETTING_TYPES: dict[str, str] = {
    **dict.fromkeys(("output_folder", "quality", "video_codec", "format", "audio_quality", "subtitles",
                     "subtitle_langs", "mode", "spotify_source", "ffmpeg_path", "player_equalizer", "tv_list", "theme"), "str"),
    **dict.fromkeys(("workers", "playlist_limit", "rate_limit_retries", "search_limit",
                     "player_volume"), "int"),
    **dict.fromkeys(("skip_existing", "playlists", "playlist_folders", "spotify", "incognito",
                     "subtitle_auto"), "bool"),
    "request_pause": "float",
}

_HISTORY_TEXT_FIELDS = ("url", "status", "title", "timestamp", "output_path", "error", "note",
                        "playlist", "thumbnail")


def clean_settings(data: Any) -> dict[str, Any]:
    if not isinstance(data, dict):
        return {}
    clean: dict[str, Any] = {}
    for key, value in data.items():
        kind = _SETTING_TYPES.get(key)
        if kind == "str":
            ok = isinstance(value, str)
        elif kind == "bool":
            ok = isinstance(value, bool)
        elif kind == "int":
            ok = isinstance(value, int) and not isinstance(value, bool) and abs(value) < 2 ** 31
        elif kind == "float":
            ok = (isinstance(value, (int, float)) and not isinstance(value, bool)
                  and math.isfinite(value))
        else:
            ok = True           # not read by the app; kept as it was
        if ok:
            clean[key] = value
    return clean


def clean_history(data: Any) -> list[dict[str, Any]]:
    """Keep the entries that are records, with their text fields as text."""
    if not isinstance(data, list):
        return []
    entries = []
    for entry in data:
        if not isinstance(entry, dict):
            continue
        for field in _HISTORY_TEXT_FIELDS:
            value = entry.get(field)
            if value is None:
                entry.pop(field, None)
            elif not isinstance(value, str):
                entry[field] = str(value)
        entries.append(entry)
    return entries


def save_text(path: Path, text: str) -> None:
    """Replace a file in one step: a crash or power cut half way leaves the old one."""
    part = path.with_suffix(".part")
    with part.open("w", encoding="utf-8") as handle:
        handle.write(text)
        handle.flush()
        os.fsync(handle.fileno())
    part.replace(path)


def parse_urls(text: str) -> list[str]:
    """Split mixed whitespace/comma input, retaining valid URL order and uniqueness."""
    values = re.split(r"[\s,]+", text)
    result: list[str] = []
    seen: set[str] = set()
    for value in values:
        url = value.strip()
        if url and url not in seen:
            seen.add(url)
            result.append(url)
    return result


def is_basic_url(url: str) -> bool:
    try:
        parsed = urlparse(url)
        return parsed.scheme in {"http", "https"} and bool(parsed.netloc) and "." in parsed.netloc
    except ValueError:
        return False


def is_queueable(url: str) -> bool:
    """A target yt-dlp can take: a real link, or a search the app queued itself."""
    return is_basic_url(url) or is_search_query(url)


def format_eta(seconds: Any) -> str:
    if seconds is None:
        return "—"
    try:
        total = int(seconds)
    except (TypeError, ValueError):
        return "—"
    if total < 0:
        return "—"
    hours, remainder = divmod(total, 3600)
    minutes, secs = divmod(remainder, 60)
    if hours:
        return f"{hours:d}:{minutes:02d}:{secs:02d}"
    if minutes:
        return f"{minutes:d}:{secs:02d}"
    return f"{secs}s"


def format_bytes(value: Any) -> str:
    number = float(value or 0)
    for unit in ("B", "KB", "MB", "GB"):
        if number < 1024 or unit == "GB":
            return f"{number:.1f} {unit}"
        number /= 1024
    return f"{number:.1f} GB"


def job_detail(job: DownloadJob) -> str:
    if job.status == "Downloading":
        if job.clip and not job.downloaded_bytes and not job.converting:
            return "Fetching that part…"
        if job.converting:
            return "Converting to H.264"
        if job.total_bytes:
            amount = f"{format_bytes(job.downloaded_bytes)} / {format_bytes(job.total_bytes)}"
        else:
            amount = format_bytes(job.downloaded_bytes)
        parts = [amount]
        if job.speed:
            parts += [f"{format_bytes(job.speed)}/s", f"{format_eta(job.eta)} left"]
        return "  ·  ".join(parts)
    if job.status == "Completed":
        if job.media_count > 1:
            done = f"{job.media_count} files"
        else:
            done = format_bytes(job.total_bytes or job.downloaded_bytes) if job.total_bytes or job.downloaded_bytes else ""
        return "  ·  ".join(filter(None, (done, "no subtitles" if job.note else "")))
    if job.status == "Skipped":
        return "It was already in your folder"
    if job.status == "Waiting":
        return "The site asked us to slow down. Trying again soon"
    if job.status == "Invalid":
        return "Check the address and paste it again"
    if job.status == "Failed":
        return job.error or "Failed"
    return ""


def default_output_dir() -> str:
    """A folder under Videos; the app's own directory is a poor default once
    the app is installed under Program Files or LocalAppData."""
    for location in (QStandardPaths.StandardLocation.MoviesLocation,
                     QStandardPaths.StandardLocation.DownloadLocation):
        base = QStandardPaths.writableLocation(location)
        if base:
            return str(Path(base) / "Video Batch Downloader")
    return str(APP_DIR / "downloads")


def app_icon() -> QIcon:
    for path in (ICON_ICO, ICON_PNG):
        if path.is_file():
            return QIcon(str(path))
    return QIcon()


class SearchWorker(QThread):
    finished_ok = Signal(int, list)
    failed = Signal(int, str)

    def __init__(self, generation: int, query: str, prefix: str, limit: int,
                 logger: logging.Logger) -> None:
        super().__init__()
        self.generation, self.query, self.prefix, self.limit, self.logger = generation, query, prefix, limit, logger

    def run(self) -> None:
        try:
            self.finished_ok.emit(
                self.generation, search_videos(self.query, self.prefix, self.limit, self.logger))
        except Exception as exc:
            self.failed.emit(self.generation, clean_error(exc) or exc.__class__.__name__)


class ClipDialog(QDialog):
    """Asks which part of a video to save. clip is None for the whole of it."""

    def __init__(self, parent: QWidget, title: str, clip: tuple[int, int] | None) -> None:
        super().__init__(parent)
        self.clip = clip
        self.setWindowTitle("Save only a part")
        self.setMinimumWidth(380)
        layout = QVBoxLayout(self)
        layout.setSpacing(12)
        name = QLabel(title)
        name.setTextFormat(Qt.TextFormat.PlainText)
        name.setWordWrap(True)
        layout.addWidget(name)
        row = QHBoxLayout()
        self.start_edit = QLineEdit(clip_time(clip[0] if clip else 0))
        self.end_edit = QLineEdit(clip_time(clip[1] if clip else 30))
        for text, edit in (("Start", self.start_edit), ("End", self.end_edit)):
            label = QLabel(text)
            label.setBuddy(edit)
            row.addWidget(label)
            row.addWidget(edit, 1)
            edit.textChanged.connect(self._check)
        layout.addLayout(row)
        self.hint = QLabel()
        self.hint.setObjectName("muted")
        layout.addWidget(self.hint)
        buttons = QHBoxLayout()
        if clip:
            whole = QPushButton("Whole video")
            whole.clicked.connect(lambda: self._finish(None))
            buttons.addWidget(whole)
        buttons.addStretch(1)
        cancel = QPushButton("Cancel")
        cancel.clicked.connect(self.reject)
        buttons.addWidget(cancel)
        self.ok_btn = QPushButton("Use this part")
        self.ok_btn.setObjectName("primary")
        self.ok_btn.setDefault(True)
        self.ok_btn.clicked.connect(lambda: self._finish(self._typed()))
        buttons.addWidget(self.ok_btn)
        layout.addLayout(buttons)
        self._check()

    def _typed(self) -> tuple[int, int] | None:
        start, end = clip_seconds(self.start_edit.text()), clip_seconds(self.end_edit.text())
        return (start, end) if start is not None and end is not None and end > start else None

    def _check(self) -> None:
        clip = self._typed()
        self.ok_btn.setEnabled(clip is not None)
        self.hint.setText(f"{clip_time(clip[1] - clip[0])} long" if clip
                          else "Write times as minutes:seconds, like 1:30. The end comes after the start.")

    def _finish(self, clip: tuple[int, int] | None) -> None:
        self.clip = clip
        self.accept()


class PlaylistWorker(QThread):
    """Resolves playlist, channel and Spotify links into individual entries.

    Runs off the GUI thread: a long playlist takes a few seconds to enumerate
    and a channel can take considerably longer.
    """

    progressed = Signal(str)
    # {source url: [PlaylistEntry]}, [(url, error)], cancelled
    finished_ok = Signal(dict, list, bool)

    def __init__(self, urls: list[str], limit: int, source: str, logger: logging.Logger) -> None:
        super().__init__()
        self.urls, self.limit, self.logger = urls, limit, logger
        self.source = source           # yt-dlp search prefix for Spotify tracks
        self.cancel = threading.Event()

    def run(self) -> None:
        found: dict[str, list[PlaylistEntry]] = {}
        problems: list[tuple[str, str]] = []
        for position, url in enumerate(self.urls, 1):
            if self.cancel.is_set():
                break
            spotify = looks_like_spotify(url)
            self.progressed.emit(
                f"Reading {'Spotify link' if spotify else 'playlist'} {position} of {len(self.urls)}…")
            try:
                entries = self._spotify(url) if spotify else expand_playlist(
                    url, self.logger, self.limit, self.cancel)
            except Exception as exc:
                # A link that cannot be read this way stays a single job rather
                # than blocking the batch (YouTube mixes, for instance).
                message = clean_error(exc) or exc.__class__.__name__
                self.logger.warning("Not expanded: %s | %s", url, message)
                problems.append((url, message))
                continue
            if entries:
                found[url] = entries
                self.logger.info("%s expanded to %d item(s)", url, len(entries))
        self.finished_ok.emit(found, problems, self.cancel.is_set())

    def _spotify(self, url: str) -> list[PlaylistEntry]:
        """Spotify's own audio is DRM-locked, so queue a search for each track."""
        name, tracks = spotify_tracks(url, self.logger, self.limit)
        if not tracks:
            raise SpotifyError("Spotify listed no tracks for that link.")
        # One track on its own is not a collection, so it gets no folder.
        collection = name if len(tracks) > 1 else ""
        return [PlaylistEntry(track.search_url(self.source), track.label, collection, url, index)
                for index, track in enumerate(tracks, 1)]


class FFmpegFetcher(QThread):
    """Downloads FFmpeg off the GUI thread."""

    progressed = Signal(int, int)
    succeeded = Signal(str)
    failed = Signal(str)

    def __init__(self, parent: Any = None) -> None:
        super().__init__(parent)
        self.cancel = threading.Event()

    def run(self) -> None:
        try:
            path = ffmpeg_setup.download_ffmpeg(
                progress=lambda done, total: self.progressed.emit(done, total),
                cancel=self.cancel,
            )
        except ffmpeg_setup.DownloadCancelled:
            self.failed.emit("")
        except Exception as exc:
            self.failed.emit(str(exc) or exc.__class__.__name__)
        else:
            self.succeeded.emit(str(path))


class YtdlpUpdater(QThread):
    """Looks for a newer yt-dlp on PyPI and unpacks it for the next launch."""

    installed = Signal(str)     # version, or "" when already current
    failed = Signal(str)

    def __init__(self, force: bool = False, max_age: float | None = None) -> None:
        super().__init__()
        self.force, self.max_age = force, max_age

    def run(self) -> None:
        try:
            self.installed.emit(ytdlp_update.check_and_install(self.force, self.max_age))
        except Exception as exc:
            self.failed.emit(str(exc) or exc.__class__.__name__)


class AppUpdateChecker(QThread):
    """Asks GitHub whether a newer release of the app is out."""

    found = Signal(object)      # app_update.Release, or None when up to date
    failed = Signal(str)

    def run(self) -> None:
        try:
            self.found.emit(app_update.check())
        except Exception as exc:
            self.failed.emit(str(exc) or exc.__class__.__name__)


class AppUpdateDownloader(QThread):
    """Downloads and verifies a release's installer or exe."""

    progressed = Signal(int, int)
    succeeded = Signal(str)
    failed = Signal(str)

    def __init__(self, asset: app_update.Asset) -> None:
        super().__init__()
        self.asset = asset
        self.cancel = threading.Event()

    def run(self) -> None:
        try:
            path = app_update.download(self.asset, lambda done, total: self.progressed.emit(done, total),
                                       self.cancel)
        except app_update.Cancelled:
            self.failed.emit("")
        except Exception as exc:
            self.failed.emit(str(exc) or exc.__class__.__name__)
        else:
            self.succeeded.emit(str(path))


class QuietLabel(QLabel):
    """There only while it says something."""

    def setText(self, text: str) -> None:
        super().setText(text)
        self.setVisible(bool(text))


class QuietButton(QPushButton):
    """There only while it can be used."""

    def __init__(self, text: str) -> None:
        super().__init__(text)
        self.setEnabled(False)

    def changeEvent(self, event: QEvent) -> None:
        super().changeEvent(event)
        if event.type() == QEvent.Type.EnabledChange:
            self.setVisible(self.isEnabled())


class Columns(QWidget):
    """Two columns side by side, or one under the other in a narrow window."""

    def __init__(self) -> None:
        super().__init__()
        self._box = QBoxLayout(QBoxLayout.Direction.LeftToRight, self)
        self._box.setContentsMargins(0, 0, 10, 0)
        self._box.setSpacing(16)
        self.sides = []
        for _ in range(2):
            side = QVBoxLayout()
            side.setSpacing(16)
            self._box.addLayout(side, 1)
            self.sides.append(side)

    def resizeEvent(self, event: Any) -> None:
        self._box.setDirection(QBoxLayout.Direction.LeftToRight if self.width() >= 860 else QBoxLayout.Direction.TopToBottom)
        super().resizeEvent(event)


class MainWindow(QMainWindow):
    def __init__(self) -> None:
        super().__init__()
        self.setWindowTitle("Video Batch Downloader")
        self.setWindowIcon(app_icon())
        self.setMinimumSize(900, 620)
        self._placed = False
        self._fit_to_screen()
        self.setAcceptDrops(True)

        self.logger = setup_logger()
        log_thread_exceptions(self.logger)
        self.events: Queue[dict[str, Any]] = Queue()
        self.manager = DownloadManager(self.events, self.logger)
        # From a worker thread: queue it, the GUI thread picks it up.
        self.manager.on_engine_failure = lambda message: self.events.put(
            {"type": "engine_failure", "error": message})
        self.jobs: list[DownloadJob] = []
        self.jobs_by_id: dict[int, DownloadJob] = {}
        self._card_rows: dict[int, int] = {}      # job id -> row in the card list
        self.queue_filter = "All"
        self._next_job_id = 1          # ids never shift: a worker holds one per job
        self._submitted: set[int] = set()
        self.settings = self._load_settings()
        self.history: list[dict[str, Any]] = self._load_history()
        self._history_index: dict[tuple[str, str], int] = {}
        self._history_dirty = False
        self._history_stale = False
        self._reindex_history()
        self._exiting = False
        self._server: QLocalServer | None = None  # hears from other copies of the app being started
        self._cleared_links: set[str] = set()     # links in the links file that are done with
        self._links_error = ""                    # why the links file could not be read
        self._tray_hint_shown = False
        self.tray: QSystemTrayIcon | None = None
        self._ffmpeg_fetcher: FFmpegFetcher | None = None
        self._ffmpeg_dialog: QProgressDialog | None = None
        self._ytdlp_updater: YtdlpUpdater | None = None
        self._app_checker: AppUpdateChecker | None = None
        self._app_release: app_update.Release | None = None    # a newer version that was found
        self._tray_about = ""                     # what a click on the tray's message opens
        self._app_downloader: AppUpdateDownloader | None = None
        self._app_dialog: QProgressDialog | None = None
        self.search_results: list[SearchResult] = []
        self._search_worker: SearchWorker | None = None
        self._search_generation = 0
        # Playlist URL -> the videos behind it, so a second Start does not have
        # to re-read every playlist over the network.
        self._expanded: dict[str, list[PlaylistEntry]] = {}
        self._not_playlists: set[str] = set()
        self._playlist_worker: PlaylistWorker | None = None
        self.images = Images(self)
        self._player: Any = None                  # the player window, made on first use
        self._player_volume = int(self.settings.get("player_volume", 80))
        self._player_equalizer = self.settings.get("player_equalizer", "")

        self._use_theme()
        self._build_ui()
        self._build_tray()
        self._check_tools()
        self._render_history()
        # Out of the way of the first paint; both checks are cheap and quiet.
        QTimer.singleShot(4000, self._startup_update_checks)
        # The app can sit in the tray for days, so starting it is not the only time to look.
        self._update_timer = QTimer(self)
        self._update_timer.setInterval(60 * 60 * 1000)
        self._update_timer.timeout.connect(lambda: self._check_app_update_if_due(starting=False))
        self._update_timer.timeout.connect(self.following.check_if_due)
        self._update_timer.start()

        self._reload_timer = QTimer(self)
        self._reload_timer.setSingleShot(True)
        self._reload_timer.setInterval(400)
        self._reload_timer.timeout.connect(self._reload_links)

        # A card that moves in or out of the current filter needs the list
        # rebuilt; during a batch that can happen many times a second, so the
        # rebuilds are coalesced rather than run per event.
        self._refresh_timer = QTimer(self)
        self._refresh_timer.setSingleShot(True)
        self._refresh_timer.setInterval(250)
        self._refresh_timer.timeout.connect(self._render_jobs)
        # The counts and chips do not need redrawing for every event a busy
        # batch produces; a few times a second reads the same to a person.
        self._summary_timer = QTimer(self)
        self._summary_timer.setSingleShot(True)
        self._summary_timer.setInterval(150)
        self._summary_timer.timeout.connect(self._update_summary)

        # Saving history and redrawing its table wait for a run of finished
        # jobs to settle, so a long playlist does not do either per video.
        self._history_timer = QTimer(self)
        self._history_timer.setSingleShot(True)
        self._history_timer.setInterval(1500)
        self._history_timer.timeout.connect(self._settle_history)
        self.tabs.currentChanged.connect(self._tab_changed)
        QApplication.styleHints().colorSchemeChanged.connect(self._windows_theme_changed)

        self._poll = QTimer(self)
        self._poll.setInterval(100)
        self._poll.timeout.connect(self._poll_events)
        self._poll.start()

    def _fit_to_screen(self) -> None:
        """Open nearly as tall as the screen allows, in the middle of it.

        The queue is a long list, so height is worth having; availableGeometry
        keeps the window clear of the taskbar, and the minimum size wins on a
        small screen so nothing is ever cut off.
        """
        screen = self.screen() or QApplication.primaryScreen()
        if screen is None:
            self.resize(WINDOW_SIZE)
            return
        area = screen.availableGeometry()
        # The title bar and borders count towards what fills the screen, and
        # they are only measurable once the window has been shown.
        frame = self.frameGeometry()
        extra_h = max(0, frame.height() - self.height())
        extra_w = max(0, frame.width() - self.width())
        height = max(self.minimumHeight(),
                     min(WINDOW_SIZE.height(), int(area.height() * WINDOW_FILL) - extra_h))
        width = max(self.minimumWidth(),
                    min(WINDOW_SIZE.width(), int(area.width() * WINDOW_FILL) - extra_w))
        self.resize(width, height)
        frame = self.frameGeometry()
        frame.moveCenter(area.center())
        # Never let the title bar end up above the top of the screen, which
        # would put it out of reach.
        self.move(max(area.left(), frame.left()), max(area.top(), frame.top()))

    def showEvent(self, event: Any) -> None:
        super().showEvent(event)
        # Now the frame has a real size, so the fit can account for it. Only
        # the first time: after that the window is wherever the person put it.
        if not self._placed:
            self._placed = True
            self._fit_to_screen()
            self.direct_edit.setFocus()

    # ------------------------------------------------------------------ UI
    def _build_ui(self) -> None:
        root = QWidget()
        self.setCentralWidget(root)
        outer = QHBoxLayout(root)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.setSpacing(0)
        outer.addWidget(self._build_side())
        main = QVBoxLayout()
        main.setContentsMargins(28, 22, 22, 14)
        main.setSpacing(12)
        outer.addLayout(main, 1)

        # Hidden unless something is actually wrong; _check_tools decides.
        self.tool_label = QLabel()
        self.tool_label.setWordWrap(True)
        self.tool_label.setVisible(False)
        main.addWidget(self.tool_label)

        self.tabs = QTabWidget()
        self.tabs.tabBar().hide()               # the side menu stands in for it
        self.tabs.addTab(self._build_downloads_tab(), "Downloads")
        self.tabs.addTab(self._build_search_tab(), "Search")
        self.tabs.addTab(self._build_history_tab(), "History")
        self.tabs.addTab(self._build_settings_tab(), "Settings")
        self.following = FollowingPage(FOLLOWS_FILE, self.logger, self.images)
        self.following.found.connect(self._new_uploads)
        self.following.download_requested.connect(self._download_uploads)
        self.following.play_requested.connect(
            lambda uploads: self.play([self._stream_item(u.url, u.title, u.thumbnail) for u in uploads]))
        self.tabs.addTab(self.following, "Following")
        self.tv = TvPage(self.logger, self.settings.get("tv_list", ""), self.images)
        self.tv.play_requested.connect(lambda channel: self.play([channel]))
        self.tabs.addTab(self.tv, "Live TV")
        self.guide = GuidePage()
        self.guide.open_requested.connect(self._open_place)
        self.tabs.addTab(self.guide, "Guide")
        self.tabs.currentChanged.connect(lambda index: self.nav[self.tabs.tabText(index)].setChecked(True))
        self.nav["Downloads"].setChecked(True)
        main.addWidget(self.tabs, 1)

        self.status_label = QuietLabel()
        self.status_label.setObjectName("muted")
        main.addWidget(self.status_label)
        self.status_label.hide()
        self._show_news_count()
        self._format_changed()
        self._update_summary()

    def _build_side(self) -> QFrame:
        side = QFrame()
        side.setObjectName("side")
        side.setFixedWidth(224)
        layout = QVBoxLayout(side)
        layout.setContentsMargins(14, 22, 14, 16)
        layout.setSpacing(4)
        top = QHBoxLayout()
        top.setContentsMargins(6, 0, 0, 16)
        top.setSpacing(10)
        logo = QLabel()
        logo.setPixmap(app_icon().pixmap(QSize(36, 36)))
        top.addWidget(logo)
        name = QLabel("Video Batch\nDownloader")
        name.setObjectName("brand")
        top.addWidget(name, 1)
        layout.addLayout(top)
        self.nav: dict[str, QPushButton] = {}
        for text, _glyph in NAV:
            button = QPushButton(f"  {text}")
            button.setObjectName("nav")
            button.setCheckable(True)
            button.setAutoExclusive(True)
            button.setIconSize(QSize(20, 20))
            button.setCursor(Qt.CursorShape.PointingHandCursor)
            button.clicked.connect(lambda _=False, n=text: self._open_place(n))
            layout.addWidget(button)
            self.nav[text] = button
        self.news_badge = QLabel()
        self.news_badge.setObjectName("badge")
        self.news_badge.setAttribute(Qt.WidgetAttribute.WA_TransparentForMouseEvents)
        row = QHBoxLayout(self.nav["Following"])
        row.addWidget(self.news_badge, 0, Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        layout.addSpacing(14)
        self.now_btn = QPushButton()
        self.now_btn.setObjectName("now")
        self.now_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.now_btn.clicked.connect(self.show_player)
        layout.addWidget(self.now_btn)
        self._show_playing()
        layout.addStretch(1)
        # Stays until the update is installed or skipped, for whoever said Later.
        self.update_btn = QPushButton()
        self.update_btn.setObjectName("primary")
        self.update_btn.setVisible(False)
        self.update_btn.clicked.connect(lambda: self._offer_app_update())
        layout.addWidget(self.update_btn)
        self._paint_nav()
        return side

    def _paint_nav(self) -> None:
        for name, glyph in NAV:
            self.nav[name].setIcon(theme.glyph_icon(chr(glyph), theme.C["ink"], theme.C["softink"]))

    def _show_playing(self) -> None:
        """What the player is on, in the side menu."""
        item = self._player.current if self._player is not None else None
        lines = [item.title, "Playing" if self._player.is_playing else "Paused"] if item else ["Player", "Nothing playing"]
        metrics = self.now_btn.fontMetrics()
        self.now_btn.setText("\n".join(metrics.elidedText(line, Qt.TextElideMode.ElideRight, 160) for line in lines).replace("&", "&&"))
        self.now_btn.setToolTip(f"Open the player: {item.title}" if item else "Open the player")

    # --------------------------------------------------------------- theme
    def _use_theme(self) -> None:
        theme.apply(QApplication.instance(), self.settings.get("theme", "light"), UI_ASSETS)

    def _theme_changed(self) -> None:
        self.settings["theme"] = self.theme_box.currentData()
        self._save_settings()
        self._use_theme()
        self._repaint_theme()

    def _windows_theme_changed(self, _scheme: Any = None) -> None:
        if self.settings.get("theme") == "system" and not self._exiting:
            theme.apply(QApplication.instance(), "system", UI_ASSETS)
            self._repaint_theme()

    def _repaint_theme(self) -> None:
        self._paint_nav()
        self.guide.refresh()
        if self._player is not None:
            self._player.use_theme()

    @staticmethod
    def _page(title: str, about: str = "") -> tuple[QWidget, QVBoxLayout, QHBoxLayout, QLabel]:
        """A screen with its name on top: (page, its layout, the row the name is in, the line under it)."""
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(12)
        top = QHBoxLayout()
        words = QVBoxLayout()
        words.setSpacing(0)
        name = QLabel(title)
        name.setObjectName("title")
        line = QLabel(about)
        line.setObjectName("muted")
        words.addWidget(name)
        words.addWidget(line)
        top.addLayout(words, 1)
        layout.addLayout(top)
        return page, layout, top, line

    def _open_place(self, name: str) -> None:
        """Show a tab by its name, or the player."""
        if name == "Player":
            self.show_player()
            return
        for index in range(self.tabs.count()):
            if self.tabs.tabText(index) == name:
                self.tabs.setCurrentIndex(index)

    def _build_downloads_tab(self) -> QWidget:
        page, layout, top, self.summary_label = self._page("Downloads")

        # --- adding links ---------------------------------------------------
        hero = QFrame()
        hero.setObjectName("hero")
        body = QVBoxLayout(hero)
        body.setContentsMargins(20, 16, 20, 18)
        body.setSpacing(10)
        head = QHBoxLayout()
        ask = QLabel("What would you like to save?")
        ask.setObjectName("heading")
        head.addWidget(ask, 1)
        self.count_label = QLabel()
        self.count_label.setObjectName("light")
        head.addWidget(self.count_label)
        body.addLayout(head)
        self.direct_edit = QPlainTextEdit()
        ask.setBuddy(self.direct_edit)
        self.direct_edit.setPlaceholderText(
            "Paste links here, as many as you like. Videos, songs, playlists and channels all work.")
        self.direct_edit.setFixedHeight(74)
        self.direct_edit.textChanged.connect(lambda: self._reload_timer.start())
        body.addWidget(self.direct_edit)

        self.file_row = QWidget()
        line = QHBoxLayout(self.file_row)
        line.setContentsMargins(0, 0, 0, 0)
        line.setSpacing(8)
        self.links_edit = QLineEdit()
        self.links_edit.setPlaceholderText("Choose a .txt file of links, or drop one onto the window")
        self.links_edit.editingFinished.connect(self._reload_links)
        self.links_edit.textChanged.connect(lambda _text: self._cleared_links.clear())
        browse = QPushButton("Browse")
        browse.setObjectName("ghost")
        browse.clicked.connect(self._browse_links)
        self.links_clear_btn = QPushButton("Clear")
        self.links_clear_btn.setObjectName("ghost")
        self.links_clear_btn.clicked.connect(self._clear_links_file)
        line.addWidget(self.links_edit, 1)
        line.addWidget(browse)
        line.addWidget(self.links_clear_btn)
        self.file_row.setVisible(False)
        body.addWidget(self.file_row)

        bar = QHBoxLayout()
        bar.setSpacing(8)
        save_as = QLabel("Save as")
        bar.addWidget(save_as)
        self.format_box = QComboBox()
        save_as.setBuddy(self.format_box)
        for label, _codec in FORMAT_CHOICES:
            self.format_box.addItem(label)
        self.format_box.setCurrentText(self.settings.get("format", FORMAT_CHOICES[0][0]))
        self.format_box.setMinimumWidth(140)
        self.format_box.setToolTip("Audio formats extract the soundtrack with FFmpeg")
        self.format_box.currentTextChanged.connect(self._format_changed)
        bar.addWidget(self.format_box)
        self.clip_btn = QPushButton("Only a part…")
        self.clip_btn.setObjectName("ghost")
        self.clip_btn.setToolTip("Save only part of the selected video, from one time to another")
        self.clip_btn.clicked.connect(self._clip_selected)
        bar.addWidget(self.clip_btn)
        self.file_toggle = QPushButton("Links from a file…")
        self.file_toggle.setObjectName("ghost")
        self.file_toggle.setCheckable(True)
        self.file_toggle.toggled.connect(self.file_row.setVisible)
        head.addWidget(self.file_toggle)
        bar.addStretch(1)
        self.cancel_btn = QuietButton("Cancel")
        self.cancel_btn.setObjectName("ghost")
        self.cancel_btn.clicked.connect(self._cancel)
        bar.addWidget(self.cancel_btn)
        self.cancel_btn.hide()
        self.start_btn = QPushButton("Start download")
        self.start_btn.setObjectName("primary")
        self.start_btn.clicked.connect(self._start)
        bar.addWidget(self.start_btn)
        body.addLayout(bar)
        self.format_hint = QLabel()
        self.format_hint.setObjectName("light")
        self.format_hint.setVisible(False)
        body.addWidget(self.format_hint)
        layout.addWidget(hero)

        # --- the queue: filters, overall progress, then the cards -----------
        bar = QHBoxLayout()
        bar.setSpacing(8)
        self.filter_buttons: dict[str, QPushButton] = {}
        for name in QUEUE_FILTERS:
            chip = QPushButton(FILTER_NAMES[name])
            chip.setObjectName("chip")
            chip.setCheckable(True)
            chip.setChecked(name == "All")
            chip.setCursor(Qt.CursorShape.PointingHandCursor)
            chip.clicked.connect(lambda _=False, n=name: self._set_filter(n))
            self.filter_buttons[name] = chip
            bar.addWidget(chip)
        bar.addStretch(1)
        self.retry_btn = QuietButton("Try again")
        self.retry_btn.setToolTip("Try everything that didn’t finish again")
        self.retry_btn.clicked.connect(self._retry_failed)
        bar.addWidget(self.retry_btn)
        self.retry_btn.hide()
        self.play_done_btn = QuietButton("Play saved")
        self.play_done_btn.setToolTip("Play everything that has finished downloading, in queue order")
        self.play_done_btn.clicked.connect(self._play_finished)
        top.addWidget(self.play_done_btn, 0, Qt.AlignmentFlag.AlignBottom)
        self.play_done_btn.hide()
        self.clear_done_btn = QuietButton("Clear saved")
        self.clear_done_btn.setToolTip("Take everything that is saved out of this list. The files stay")
        self.clear_done_btn.clicked.connect(self._clear_finished)
        top.addWidget(self.clear_done_btn, 0, Qt.AlignmentFlag.AlignBottom)
        self.clear_done_btn.hide()
        layout.addLayout(bar)

        self.batch_bar = QProgressBar()
        self.batch_bar.setRange(0, 1000)
        self.batch_bar.setTextVisible(False)
        self.batch_bar.setFixedHeight(6)
        layout.addWidget(self.batch_bar)

        self.jobs_list = CardList(self._job_card, self.images)
        self.jobs_list.setUniformItemSizes(True)      # lets the view skip measuring every row
        self.jobs_list.cards.clicked.connect(
            lambda index, action: self.card_action(self.jobs_by_id[index.data(Qt.ItemDataRole.UserRole)], action))
        self.jobs_list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.jobs_list.customContextMenuRequested.connect(self._job_menu)
        self.jobs_list.itemDoubleClicked.connect(self._card_double_clicked)
        self.empty_label = QLabel(EMPTY_QUEUE)
        self.empty_label.setObjectName("muted")
        self.empty_label.linkActivated.connect(self._open_place)
        self.empty_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(self.empty_label)
        layout.addWidget(self.jobs_list, 1)
        return page

    def _job_card(self, index: QModelIndex) -> Card | None:
        job = self.jobs_by_id.get(index.data(Qt.ItemDataRole.UserRole))
        if job is None:
            return None
        tag, tone = STATUS_TAGS.get(job.status, (job.status, ""))
        busy = job.status == "Downloading"
        if busy and (job.total_bytes or job.converting) and job.progress:
            tag = f"{job.progress:.0%}"
        buttons: tuple[tuple[str, str], ...] = ()
        if job.status in RETRYABLE:
            buttons = (("Retry", "Try again"),)
        elif job.status in {"Completed", "Skipped"} and job.output_path:
            buttons = (("Play", "Play"),) if is_playable(job.output_path) else (("Open", "Open"),)
        about = [job.playlist_title, f"only {clip_label(job.clip)}" if job.clip else "", source_label(job.url), job_detail(job)]
        if job.status == "Failed":
            about = [job_detail(job)]           # the reason matters most
        return Card(job.title or job.url, "  ·  ".join(filter(None, about)), job.thumbnail, tag=tag, tone=tone,
                    progress=(job.progress if job.total_bytes or job.converting else 0.0) if busy else None, buttons=buttons)

    def _build_search_tab(self) -> QWidget:
        page, layout, _top, _line = self._page("Search", "Find a song or video without a link.")
        bar = QHBoxLayout()
        bar.setSpacing(8)
        self.search_edit = QLineEdit()
        self.search_edit.setPlaceholderText("A song, an artist, a video…")
        self.search_edit.setAccessibleName("Search for")
        self.search_edit.setClearButtonEnabled(True)
        self.search_edit.returnPressed.connect(self._run_search)
        self.search_site = QComboBox()
        self.search_site.setAccessibleName("Where to search")
        for name, key in SEARCH_SITES:
            self.search_site.addItem(name, key)
        self.search_site.setMinimumWidth(140)
        self.search_limit = QSpinBox()
        self.search_limit.setAccessibleName("How many results")
        self.search_limit.setRange(1, MAX_RESULTS)
        self.search_limit.setValue(int(self.settings.get("search_limit", 15)))
        self.search_limit.setSuffix(" results")
        self.search_limit.setMinimumWidth(120)
        self.search_btn = QPushButton("Search")
        self.search_btn.setObjectName("primary")
        self.search_btn.clicked.connect(self._run_search)
        bar.addWidget(self.search_edit, 1)
        bar.addWidget(self.search_site)
        bar.addWidget(self.search_limit)
        bar.addWidget(self.search_btn)
        layout.addLayout(bar)

        self.search_grid = CardGrid(self._search_card, self.images, least=250, ratio=9 / 16, picks=True)
        self.search_grid.setAccessibleName("Results")
        self.search_grid.itemDoubleClicked.connect(lambda item: self._queue_results([self.search_results[self.search_grid.row(item)]]))
        self.search_grid.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.search_grid.customContextMenuRequested.connect(self._search_menu)
        self.search_grid.itemSelectionChanged.connect(self._update_search_selection)
        layout.addWidget(self.search_grid, 1)

        foot = QFrame()
        foot.setObjectName("card")
        footer = QHBoxLayout(foot)
        footer.setContentsMargins(16, 10, 12, 10)
        self.search_status = QLabel("Results show up here. Click the ones you like.")
        self.search_status.setObjectName("muted")
        footer.addWidget(self.search_status, 1)
        self.pick_btn = QPushButton("Pick all")
        self.pick_btn.clicked.connect(self._pick_all_results)
        self.stream_btn = QPushButton("Play")
        self.stream_btn.setToolTip("Play what you picked without downloading it")
        self.stream_btn.clicked.connect(self._stream_search_results)
        self.add_selected_btn = QPushButton("Download")
        self.add_selected_btn.setToolTip("Put what you picked in Downloads")
        self.add_selected_btn.setObjectName("primary")
        self.add_selected_btn.clicked.connect(lambda: self._queue_results(self._picked_results()))
        for btn in (self.pick_btn, self.stream_btn, self.add_selected_btn):
            btn.setEnabled(False)
            footer.addWidget(btn)
        layout.addWidget(foot)
        return page

    def _search_card(self, index: QModelIndex) -> Card | None:
        if index.row() >= len(self.search_results):
            return None
        result = self.search_results[index.row()]
        views = format_views(result.view_count)
        return Card(result.title, "  ·  ".join(filter(None, (result.uploader, f"{views} views" if result.view_count else ""))),
                    result.thumbnail, badge=format_duration(result.duration).strip("—- "))

    # -------------------------------------------------------------- search
    def _run_search(self) -> None:
        query = self.search_edit.text().strip()
        if not query:
            return
        if is_basic_url(query):
            self._append_direct(query)
            self.search_status.setText("That looks like a link — added it to the direct links box.")
            self.tabs.setCurrentIndex(0)
            return
        self._search_generation += 1
        prefix = self.search_site.currentData()
        self.search_btn.setEnabled(False)
        self.search_btn.setText("Searching…")
        self.search_status.setText(f"Searching {self.search_site.currentText()} for “{query}”…")
        worker = SearchWorker(self._search_generation, query, prefix, self.search_limit.value(), self.logger)
        worker.finished_ok.connect(self._search_finished)
        worker.failed.connect(self._search_failed)
        worker.finished.connect(worker.deleteLater)
        # Held until it finishes: a second search replaces _search_worker, and
        # dropping a running QThread aborts the process.
        worker_threads.track(worker)
        self._search_worker = worker
        worker.start()

    def _search_done(self) -> None:
        self.search_btn.setEnabled(True)
        self.search_btn.setText("Search")

    def _search_finished(self, generation: int, results: list) -> None:
        if generation != self._search_generation:
            return
        self._search_done()
        self.search_results = list(results)
        self._render_search_results()
        site = self.search_site.currentText()
        self.search_status.setText(f"{len(results)} result{'s' if len(results) != 1 else ''} from {site}." if results else f"No results on {site}.")

    def _search_failed(self, generation: int, error: str) -> None:
        if generation != self._search_generation:
            return
        self._search_done()
        self.search_status.setText(f"Search failed: {error}")
        self.logger.error("Search failed: %s", error)

    def _render_search_results(self) -> None:
        self.search_grid.clear()
        for result in self.search_results:
            item = QListWidgetItem(result.title)
            item.setToolTip(f"{result.title}\n{result.url}")
            self.search_grid.addItem(item)
        self._update_search_selection()

    def _picked_results(self) -> list[SearchResult]:
        return [self.search_results[row] for row in sorted(self.search_grid.row(item) for item in self.search_grid.selectedItems())]

    def _update_search_selection(self) -> None:
        count, total = len(self.search_grid.selectedItems()), self.search_grid.count()
        self.pick_btn.setEnabled(total > 0)
        self.pick_btn.setText("Pick none" if total and count == total else "Pick all")
        for button, text in ((self.stream_btn, "Play"), (self.add_selected_btn, "Download")):
            button.setEnabled(count > 0)
            button.setText(f"{text} {count}" if count else text)

    def _pick_all_results(self) -> None:
        if len(self.search_grid.selectedItems()) == self.search_grid.count():
            self.search_grid.clearSelection()
        else:
            self.search_grid.selectAll()

    def _queue_results(self, results: list[SearchResult]) -> None:
        if not results:
            return
        existing = set(self._collect_urls())
        new_urls = [r.url for r in results if r.url not in existing]
        if new_urls:
            self._append_direct("\n".join(new_urls))
            self._reload_links()
        skipped = len(results) - len(new_urls)
        msg = f"Added {len(new_urls)} link{'s' if len(new_urls) != 1 else ''} to the queue"
        if skipped:
            msg += f" ({skipped} already queued)"
        self.search_status.setText(msg + ".")
        self.status_label.setText(msg + ".")
        self.search_grid.clearSelection()
        self.tabs.setCurrentIndex(0)

    def _build_history_tab(self) -> QWidget:
        page, layout, top, self.history_count = self._page("History")
        self.clear_history_btn = QPushButton("Clear history")
        self.clear_history_btn.clicked.connect(self._clear_history)
        top.addWidget(self.clear_history_btn, 0, Qt.AlignmentFlag.AlignBottom)
        self.history_list = CardList(self._history_card, self.images)
        self.history_list.setAccessibleName("History")
        self.history_list.cards.clicked.connect(self._history_action)
        self.history_list.itemDoubleClicked.connect(lambda item: self._open_history(item.data(Qt.ItemDataRole.UserRole)))
        self.history_list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.history_list.customContextMenuRequested.connect(self._history_menu)
        layout.addWidget(self.history_list, 1)
        return page

    @staticmethod
    def _history_card(index: QModelIndex) -> Card | None:
        entry = index.data(Qt.ItemDataRole.UserRole)
        if not isinstance(entry, dict):
            return Card(index.data(Qt.ItemDataRole.DisplayRole) or "", header=True)
        path, status, url = entry.get("output_path", ""), entry.get("status", ""), entry.get("url", "")
        clock = entry.get("timestamp", "")[11:16]
        failed = status == "Failed"
        about = [entry.get("error", "")] if failed and entry.get("error") else [source_label(url) if url else "", Path(path).name if path else ""]
        tag, tone = ("", "") if status in {"Completed", "Skipped"} else STATUS_TAGS.get(status, (status, ""))
        buttons = [("play", "Play")] if is_playable(path) else []
        if path:
            buttons.append(("folder", "Show in folder"))
        return Card(entry.get("title") or url, "  ·  ".join(filter(None, (clock, *about))), entry.get("thumbnail", ""),
                    tag=tag, tone=tone, buttons=tuple(buttons))

    def _history_action(self, index: QModelIndex, action: str) -> None:
        entry = index.data(Qt.ItemDataRole.UserRole)
        if action == "folder":
            self._reveal(entry.get("output_path", ""))
        else:
            self.play([self._history_item(entry)])

    @staticmethod
    def _group(column: QVBoxLayout, title: str) -> QVBoxLayout:
        """A card of settings under a heading."""
        card = QFrame()
        card.setObjectName("card")
        inside = QVBoxLayout(card)
        inside.setContentsMargins(20, 16, 20, 16)
        inside.setSpacing(8)
        name = QLabel(title)
        name.setObjectName("heading")
        inside.addWidget(name)
        column.addWidget(card)
        return inside

    @staticmethod
    def _row(group: QVBoxLayout, text: str, *widgets: QWidget) -> QLabel:
        """One setting: its name, then what changes it."""
        row = QHBoxLayout()
        row.setSpacing(8)
        label = QLabel(text)
        label.setBuddy(widgets[0])
        if text:
            row.addWidget(label, 1)
        for widget in widgets:
            wide = isinstance(widget, QLineEdit)
            if not wide and not isinstance(widget, QPushButton):
                widget.setMinimumWidth(130)
            row.addWidget(widget, 2 if wide else 0)
        group.addLayout(row)
        return label

    def _build_settings_tab(self) -> QWidget:
        page, outer, _top, _line = self._page("Settings", "Make it work the way you like.")
        columns = Columns()
        left, right = columns.sides

        look = self._group(left, "Look")
        self.theme_box = QComboBox()
        for name, mode in theme.THEMES:
            self.theme_box.addItem(name, mode)
        self.theme_box.setCurrentIndex(max(0, self.theme_box.findData(self.settings.get("theme", "light"))))
        self.theme_box.currentIndexChanged.connect(self._theme_changed)
        self._row(look, "Theme", self.theme_box)

        paths = self._group(left, "Where things go")
        self.output_edit = QLineEdit(self.settings.get("output_folder", default_output_dir()))
        self.ffmpeg_edit = QLineEdit(self.settings.get("ffmpeg_path", ""))
        self.ffmpeg_edit.setPlaceholderText("Found by itself. Choose another here")
        self.ffmpeg_edit.editingFinished.connect(self._check_tools)
        out_btn = QPushButton("Browse")
        out_btn.clicked.connect(self._browse_output)
        ff_btn = QPushButton("Browse")
        ff_btn.clicked.connect(self._browse_ffmpeg)
        self._row(paths, "Save to", self.output_edit, out_btn)
        self.ffmpeg_get_btn = QPushButton("Download")
        self.ffmpeg_get_btn.setToolTip("Fetch a static FFmpeg build from gyan.dev into the app folder")
        self.ffmpeg_get_btn.clicked.connect(self._fetch_ffmpeg)
        self.ffmpeg_get_btn.setVisible(ffmpeg_setup.is_supported())
        self.ffmpeg_status = QLabel()
        self.ffmpeg_status.setObjectName("muted")
        self.ffmpeg_status.setWordWrap(True)
        self.quality_box = QComboBox()
        self.quality_box.addItems(["Best available", "2160p", "1440p", "1080p", "720p", "480p", "360p"])
        self.quality_box.setCurrentText(self.settings.get("quality", "Best available"))
        self.bitrate_box = QComboBox()
        self.bitrate_box.addItems([f"{rate} kbps" for rate in AUDIO_BITRATES])
        self.bitrate_box.setCurrentText(f"{self.settings.get('audio_quality', '192')} kbps")
        self.mode_box = QComboBox()
        self.mode_box.addItems(["Sequential", "Parallel"])
        self.mode_box.setCurrentText(self.settings.get("mode", "Parallel"))
        self.mode_box.currentTextChanged.connect(self._mode_changed)
        self.workers_spin = QSpinBox()
        self.workers_spin.setRange(1, 5)
        self.workers_spin.setValue(int(self.settings.get("workers", 3)))
        self.skip_check = QCheckBox("Skip what I already have")
        self.skip_check.setChecked(bool(self.settings.get("skip_existing", True)))
        self.codec_box = QComboBox()
        for label, code, note in VIDEO_CODEC_CHOICES:
            self.codec_box.addItem(label, code)
            self.codec_box.setItemData(self.codec_box.count() - 1, note, Qt.ItemDataRole.ToolTipRole)
        saved_codec = self.settings.get("video_codec", DEFAULT_VIDEO_CODEC)
        self.codec_box.setCurrentIndex(max(0, self.codec_box.findData(saved_codec)))
        self.codec_box.setToolTip("H.264 is always what you get, converted if need be. "
                                  "The others are used when the site offers them")
        self.codec_box.currentIndexChanged.connect(self._codec_changed)
        self.codec_note = QLabel()
        self.codec_note.setObjectName("muted")
        self.codec_note.setWordWrap(True)
        paths.addWidget(self.skip_check)
        media = self._group(right, "Video and music")
        self.quality_label = self._row(media, "Video quality", self.quality_box, self.bitrate_box)
        self.codec_label = self._row(media, "Video type", self.codec_box)
        media.addWidget(self.codec_note)
        self._codec_changed()

        self.pause_spin = QDoubleSpinBox()
        self.pause_spin.setRange(0.0, 5.0)
        self.pause_spin.setSingleStep(0.25)
        self.pause_spin.setDecimals(2)
        self.pause_spin.setSuffix(" s")
        self.pause_spin.setSpecialValueText("Off")
        self.pause_spin.setValue(float(self.settings.get("request_pause", 0.75)))
        self.pause_spin.setToolTip("A gap between the requests each download makes, so a long "
                                   "batch is less likely to be throttled")
        self.pause_spin.valueChanged.connect(self._pacing_changed)
        self.throttle_retry_spin = QSpinBox()
        self.throttle_retry_spin.setRange(0, 5)
        self.throttle_retry_spin.setValue(int(self.settings.get("rate_limit_retries", 2)))
        self.throttle_retry_spin.setToolTip("How many further goes a download gets when the site "
                                            "turns it away rather than the video being unavailable")
        self.throttle_retry_spin.valueChanged.connect(self._pacing_changed)
        speed = self._group(right, "Speed")
        self._row(speed, "Downloads at once", self.workers_spin, self.mode_box)
        self._row(speed, "Pause between requests", self.pause_spin)
        self._row(speed, "Tries when a site is busy", self.throttle_retry_spin)
        self.pacing_hint = QLabel()
        self.pacing_hint.setObjectName("muted")
        self.pacing_hint.setWordWrap(True)
        speed.addWidget(self.pacing_hint)

        lists = self._group(right, "Playlists and channels")
        self.playlist_check = QCheckBox("Get every video in a playlist")
        self.playlist_check.setChecked(bool(self.settings.get("playlists", True)))
        self.playlist_check.toggled.connect(self._playlists_changed)
        self.playlist_folder_check = QCheckBox("Give each playlist its own folder")
        self.playlist_folder_check.setChecked(bool(self.settings.get("playlist_folders", True)))
        self.playlist_folder_check.toggled.connect(self._playlists_changed)
        self.playlist_limit_spin = QSpinBox()
        self.playlist_limit_spin.setRange(0, 5000)
        self.playlist_limit_spin.setValue(int(self.settings.get("playlist_limit", 0)))
        self.playlist_limit_spin.setSpecialValueText("All")
        self.playlist_limit_spin.setToolTip("A cap on how many videos one playlist contributes; 0 takes all of them")
        self.playlist_limit_spin.valueChanged.connect(self._playlist_limit_changed)
        lists.addWidget(self.playlist_check)
        lists.addWidget(self.playlist_folder_check)
        self.playlist_limit_label = self._row(lists, "Videos per playlist", self.playlist_limit_spin)
        self.playlist_hint = QLabel()
        self.playlist_hint.setObjectName("muted")
        self.playlist_hint.setWordWrap(True)
        lists.addWidget(self.playlist_hint)

        spot = self._group(right, "Spotify")
        self.spotify_check = QCheckBox("Find the songs behind Spotify links")
        self.spotify_check.setChecked(bool(self.settings.get("spotify", True)))
        self.spotify_check.toggled.connect(self._spotify_changed)
        self.spotify_source = QComboBox()
        for label, prefix in MATCH_SOURCES:
            self.spotify_source.addItem(label, prefix)
        saved_source = self.settings.get("spotify_source", DEFAULT_MATCH_SOURCE)
        index = self.spotify_source.findData(saved_source)
        self.spotify_source.setCurrentIndex(index if index >= 0 else 0)
        self.spotify_source.setMinimumWidth(140)
        self.spotify_source.currentTextChanged.connect(self._spotify_changed)
        self.spotify_hint = QLabel()
        self.spotify_hint.setObjectName("muted")
        self.spotify_hint.setWordWrap(True)
        spot.addWidget(self.spotify_check)
        self.spotify_source_label = self._row(spot, "Look for them on", self.spotify_source)
        spot.addWidget(self.spotify_hint)

        privacy = self._group(left, "Privacy")
        self.incognito_check = QCheckBox("Incognito: keep new downloads out of History")
        self.incognito_check.setChecked(bool(self.settings.get("incognito", False)))
        self.incognito_check.toggled.connect(self._incognito_changed)
        self.incognito_hint = QLabel()
        self.incognito_hint.setObjectName("muted")
        self.incognito_hint.setWordWrap(True)
        privacy.addWidget(self.incognito_check)
        privacy.addWidget(self.incognito_hint)

        subs = self._group(left, "Subtitles")
        self.subs_box = QComboBox()
        for label, _mode in SUBTITLE_CHOICES:
            self.subs_box.addItem(label)
        self.subs_box.setCurrentText(self.settings.get("subtitles", SUBTITLE_CHOICES[0][0]))
        self.subs_box.setMinimumWidth(170)
        self.subs_box.currentTextChanged.connect(self._subtitles_changed)
        self.subs_lang_edit = QLineEdit(self.settings.get("subtitle_langs", DEFAULT_SUBTITLE_LANGS))
        self.subs_lang_edit.setPlaceholderText("en, es  —  or all for every language offered")
        self.subs_lang_edit.textChanged.connect(self._subtitles_changed)
        self.subs_auto_check = QCheckBox("Use automatic captions when there are no others")
        self.subs_auto_check.setChecked(bool(self.settings.get("subtitle_auto", True)))
        self.subs_hint = QLabel()
        self.subs_hint.setObjectName("muted")
        self.subs_hint.setWordWrap(True)
        self._row(subs, "Subtitles", self.subs_box)
        self.subs_lang_label = self._row(subs, "Languages", self.subs_lang_edit)
        subs.addWidget(self.subs_auto_check)
        subs.addWidget(self.subs_hint)

        tools = self._group(left, "FFmpeg")
        tools.addWidget(self.ffmpeg_status)
        self._row(tools, "", self.ffmpeg_edit, ff_btn, self.ffmpeg_get_btn)
        self._build_updates_group(self._group(left, "Updates"))

        note = QLabel("Video quality is a maximum height; lower-resolution sources are never upscaled. "
                      "Audio formats download the best available audio stream and convert it with FFmpeg "
                      "(FLAC and WAV are lossless, so bitrate does not apply). "
                      "Subtitles never fail a download: when a video has none in the languages asked for, "
                      "or the caption file will not come down, the video is kept anyway. "
                      "Settings are saved when a download starts and on exit.")
        note.setObjectName("muted")
        note.setWordWrap(True)
        right.addWidget(note)
        for side in columns.sides:
            side.addStretch(1)
        outer.addWidget(self._scrollable(columns), 1)
        self._mode_changed()
        self._incognito_changed()
        self._pacing_changed()
        self._spotify_changed()
        self._playlists_changed()
        return page

    def _build_updates_group(self, group: QVBoxLayout) -> None:
        self.versions_label = QLabel()
        self.versions_label.setObjectName("muted")
        self.versions_label.setWordWrap(True)
        self.versions_label.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        group.addWidget(self.versions_label)
        self.app_update_check = QCheckBox("Tell me about new versions")
        self.app_update_check.setToolTip("Looks on GitHub when the app starts and twice a day")
        self.app_update_check.setChecked(bool(self.settings.get("check_app_updates", True)))
        self.ytdlp_auto_check = QCheckBox("Keep yt-dlp up to date")
        self.ytdlp_auto_check.setToolTip("Checks PyPI once a day, and again soon after a download fails")
        self.ytdlp_auto_check.setChecked(bool(self.settings.get("auto_update_ytdlp", True)))
        self.app_update_btn = QPushButton("Check for updates")
        self.app_update_btn.clicked.connect(lambda: self._check_app_update(manual=True))
        self.ytdlp_update_btn = QPushButton("Update yt-dlp now")
        self.ytdlp_update_btn.clicked.connect(lambda: self._start_ytdlp_update(force=True, manual=True))
        group.addWidget(self.app_update_check)
        group.addWidget(self.ytdlp_auto_check)
        row = QHBoxLayout()
        row.addWidget(self.app_update_btn)
        row.addWidget(self.ytdlp_update_btn)
        row.addStretch(1)
        group.addLayout(row)
        self.updates_status = QLabel()
        self.updates_status.setObjectName("muted")
        self.updates_status.setWordWrap(True)
        group.addWidget(self.updates_status)
        self._show_versions()

    def _show_versions(self) -> None:
        if not hasattr(self, "versions_label"):
            return
        ytdlp = ytdlp_update.active_version or "not loaded"
        where = {"updated": "downloaded update", "bundled": "came with the app"}.get(
            ytdlp_update.active_source, "")
        backup = (f"pytubefix {fallback.pytubefix.__version__}" if fallback.available()
                  else f"unavailable ({fallback.PYTUBEFIX_IMPORT_ERROR})")
        self.versions_label.setText(
            f"App {APP_VERSION}  ·  yt-dlp {ytdlp}{f' ({where})' if where else ''}  ·  "
            f"backup downloader for YouTube: {backup}")

    # ------------------------------------------------------------ updates
    def _startup_update_checks(self) -> None:
        threading.Thread(target=app_update.clean_leftovers, daemon=True).start()
        if ytdlp_update.activation_error:
            self.updates_status.setText(
                "The downloaded yt-dlp would not load, so the one that came with the app is in use: "
                + ytdlp_update.activation_error)
        if self.ytdlp_auto_check.isChecked():
            self._start_ytdlp_update()
        self._check_app_update_if_due(starting=True)
        self.following.check_if_due()

    def _check_app_update_if_due(self, starting: bool) -> None:
        last = float(self.settings.get("last_app_update_check", 0) or 0)
        if self.app_update_check.isChecked() and app_update.due(last):
            self._check_app_update(manual=False, starting=starting)

    def _start_ytdlp_update(self, force: bool = False, manual: bool = False,
                            max_age: float | None = None) -> None:
        if self._ytdlp_updater is not None:
            return
        if not force and not ytdlp_update.due(max_age=max_age):
            return
        worker = YtdlpUpdater(force, max_age)
        worker_threads.track(worker)
        worker.finished.connect(worker.deleteLater)
        worker.installed.connect(lambda version: self._ytdlp_updated(version, manual))
        worker.failed.connect(lambda error: self._ytdlp_update_failed(error, manual))
        worker.finished.connect(self._ytdlp_update_finished)
        self._ytdlp_updater = worker
        self.ytdlp_update_btn.setEnabled(False)
        if manual:
            self.updates_status.setText("Checking PyPI for a newer yt-dlp…")
        worker.start()

    def _ytdlp_update_finished(self) -> None:
        self._ytdlp_updater = None
        self.ytdlp_update_btn.setEnabled(True)

    def _ytdlp_updated(self, version: str, manual: bool) -> None:
        if not version:
            if manual:
                waiting = ytdlp_update.pending_version()
                self.updates_status.setText(
                    f"yt-dlp {waiting} is already downloaded. Restart the app to start using it."
                    if waiting else f"yt-dlp {ytdlp_update.active_version} is the newest.")
            return
        message = f"yt-dlp {version} was downloaded. Restart the app to start using it."
        self.updates_status.setText(message)
        self.tool_label.setText(message)
        self.tool_label.setToolTip("")
        theme.tone(self.tool_label, "ok")
        self.tool_label.setVisible(True)

    def _ytdlp_update_failed(self, error: str, manual: bool) -> None:
        self.logger.warning("yt-dlp update check failed: %s", error)
        if manual:
            self.updates_status.setText(f"Could not update yt-dlp: {error}")

    def _check_app_update(self, manual: bool, starting: bool = False) -> None:
        if self._app_checker is not None or self._app_downloader is not None:
            return
        checker = AppUpdateChecker()
        worker_threads.track(checker)
        checker.finished.connect(checker.deleteLater)
        checker.found.connect(lambda release: self._app_update_found(release, manual, starting))
        checker.failed.connect(lambda error: self._app_update_failed(error, manual))
        checker.finished.connect(lambda: setattr(self, "_app_checker", None))
        checker.finished.connect(lambda: self.app_update_btn.setEnabled(True))
        self._app_checker = checker
        self.app_update_btn.setEnabled(False)
        if manual:
            self.updates_status.setText("Checking GitHub for a new release…")
        checker.start()

    def _app_update_failed(self, error: str, manual: bool) -> None:
        self.logger.warning("App update check failed: %s", error)
        if manual:
            self.updates_status.setText(f"Could not reach GitHub: {error}")

    def _app_update_found(self, release: app_update.Release | None, manual: bool, starting: bool = False) -> None:
        self.settings["last_app_update_check"] = datetime.datetime.now().timestamp()
        if release is None:
            if manual:
                self.updates_status.setText(f"Version {APP_VERSION} is the newest release.")
            return
        if not manual and self.settings.get("skipped_app_version") == release.version:
            return
        self.updates_status.setText(f"Version {release.version} is available.")
        self._app_release = release
        self.update_btn.setText(f"Update to {release.version}")
        self.update_btn.setVisible(True)
        if self.isVisible():
            # Found while the app was in use: the button is enough, a dialog would interrupt.
            if manual or starting:
                self._offer_app_update()
        elif self.tray:
            self._tray_about = "update"
            self.tray.showMessage(f"Version {release.version} is available", "Click to see what's new and update.",
                                  QSystemTrayIcon.MessageIcon.Information, 10000)

    def _tray_message_clicked(self) -> None:
        self._show_window()
        if self._tray_about == "update":
            self._offer_app_update()
        elif self._tray_about:
            self._open_place(self._tray_about)

    def _offer_app_update(self) -> None:
        """What is new in the version that was found, and the choice to install it."""
        release = self._app_release
        if release is None or self._app_downloader is not None:
            return
        notes = release.notes.strip()
        if len(notes) > 1200:
            notes = notes[:1200].rsplit("\n", 1)[0] + "\n…"
        box = QMessageBox(self)
        box.setWindowTitle("Update available")
        box.setIcon(QMessageBox.Icon.Information)
        box.setText(f"<b>{release.title}</b><br>You have version {APP_VERSION}; "
                    f"version {release.version} is out.")
        box.setInformativeText(notes or "")
        install = None
        if release.asset is not None:
            size = f" ({release.asset.size / 1_048_576:.0f} MB)" if release.asset.size else ""
            install = box.addButton(f"Download and install{size}", QMessageBox.ButtonRole.AcceptRole)
        page = box.addButton("Open release page", QMessageBox.ButtonRole.HelpRole)
        skip = box.addButton("Skip this version", QMessageBox.ButtonRole.DestructiveRole)
        box.addButton("Later", QMessageBox.ButtonRole.RejectRole)
        box.exec()
        clicked = box.clickedButton()
        if install is not None and clicked is install:
            self._download_app_update(release)
        elif clicked is page:
            QDesktopServices.openUrl(QUrl(release.page))
        elif clicked is skip:
            self.settings["skipped_app_version"] = release.version
            self.update_btn.setVisible(False)

    def _download_app_update(self, release: app_update.Release) -> None:
        if release.asset is None or self._app_downloader is not None:
            return
        dialog = QProgressDialog(f"Downloading version {release.version}…", "Cancel", 0, 100, self)
        dialog.setWindowTitle("Update")
        dialog.setAutoClose(False)
        dialog.setAutoReset(False)
        dialog.setMinimumDuration(0)
        dialog.setValue(0)
        worker = AppUpdateDownloader(release.asset)
        worker_threads.track(worker, worker.cancel.set)
        worker.finished.connect(worker.deleteLater)
        dialog.canceled.connect(worker.cancel.set)
        worker.progressed.connect(
            lambda done, total: dialog.setValue(int(done * 100 / total)) if total else None)
        worker.succeeded.connect(lambda path: self._install_app_update(path, release))
        worker.failed.connect(self._app_download_failed)
        worker.finished.connect(lambda: setattr(self, "_app_downloader", None))
        worker.finished.connect(dialog.close)
        self._app_downloader, self._app_dialog = worker, dialog
        worker.start()

    def _app_download_failed(self, error: str) -> None:
        if not error:
            self.updates_status.setText("Update download cancelled.")
            return
        self.logger.error("App update download failed: %s", error)
        self.updates_status.setText(f"Update failed: {error}")
        QMessageBox.warning(self, "Update failed", error)

    def _install_app_update(self, path: str, release: app_update.Release) -> None:
        if self.manager.active and QMessageBox.question(
            self, "Install update",
            f"Version {release.version} is ready. Installing it closes the app, which stops the "
            "downloads that are running (they can be retried afterwards). Install now?",
        ) != QMessageBox.StandardButton.Yes:
            self.updates_status.setText(
                f"Version {release.version} was downloaded but not installed. Check again to install it.")
            return
        self.logger.info("Installing version %s from %s", release.version, path)
        if self._server is not None:
            self._server.close()            # or the new version would hand over to this one and quit
        try:
            app_update.install(Path(path))
        except Exception as exc:
            if self._server is not None:
                self._server.listen(instance_name())
            self.logger.exception("Could not start the update")
            QMessageBox.warning(self, "Update failed", f"Could not start the new version: {exc}")
            return
        self._exiting = True
        self._shutdown()
        QApplication.instance().quit()

    @staticmethod
    def _scrollable(page: QWidget) -> QWidget:
        """Let a tab scroll rather than squash its controls on a short window."""
        area = QScrollArea()
        area.setWidget(page)
        area.setWidgetResizable(True)
        area.setFrameShape(QFrame.Shape.NoFrame)
        area.viewport().setAutoFillBackground(False)
        page.setAutoFillBackground(False)
        return area

    def _build_tray(self) -> None:
        if not QSystemTrayIcon.isSystemTrayAvailable():
            return
        icon = app_icon()
        if icon.isNull():
            icon = self.style().standardIcon(QStyle.StandardPixmap.SP_ArrowDown)
        self.tray = QSystemTrayIcon(icon, self)
        self.tray.setToolTip("Video Batch Downloader")
        menu = QMenu()
        show = QAction("Show", menu)
        show.triggered.connect(self._show_window)
        quit_action = QAction("Exit", menu)
        quit_action.triggered.connect(self._exit_app)
        menu.addAction(show)
        menu.addSeparator()
        menu.addAction(quit_action)
        self.tray.setContextMenu(menu)
        self.tray.activated.connect(self._tray_activated)
        self.tray.messageClicked.connect(self._tray_message_clicked)

    # ---------------------------------------------------------------- links
    def _show_file_source(self) -> None:
        if not self.file_toggle.isChecked():
            self.file_toggle.setChecked(True)

    def _clear_links_file(self) -> None:
        self.links_edit.clear()
        self._reload_links()

    def _browse_links(self) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Choose links file", "", "Text files (*.txt);;All files (*.*)")
        if path:
            self._use_links_file(path)
            self._reload_links()

    def _use_links_file(self, path: str) -> None:
        self._cleared_links.clear()         # the same file chosen again is wanted again
        self.links_edit.setText(path)
        self._show_file_source()

    def _collect_urls(self) -> list[str]:
        urls: list[str] = []
        self._links_error = ""
        path_text = self.links_edit.text().strip()
        if path_text:
            try:
                text = Path(path_text).read_text(encoding="utf-8-sig", errors="replace")
                urls.extend(url for url in parse_urls(text) if url not in self._cleared_links)
            except OSError as exc:
                self._links_error = str(exc)
        urls.extend(parse_urls(self.direct_edit.toPlainText()))
        seen: set[str] = set()
        merged: list[str] = []
        for url in urls:
            if url not in seen:
                seen.add(url)
                merged.append(url)
        return merged

    def _reload_links(self) -> None:
        """Rebuild the queue from the links box, keeping what is already there.

        This runs while downloads are in flight too: links dropped in mid-batch
        join the queue and are handed to the running batch.
        """
        if self._playlist_worker is not None:
            return
        prior: dict[str, list[DownloadJob]] = {}
        for job in self.jobs:
            prior.setdefault(job.url, []).append(job)
        placed: set[tuple[str, str]] = set()
        self.jobs = []
        playlists = 0
        for url in self._collect_urls():
            entries = self._expanded.get(url) if self._expands(url) else None
            if entries:
                playlists += 1
                for entry in entries:
                    self._add_job(prior, placed, entry.url, title=entry.title, playlist_title=entry.playlist_title,
                                  playlist_url=entry.playlist_url, playlist_index=entry.playlist_index,
                                  thumbnail=entry.thumbnail)
            else:
                self._add_job(prior, placed, url)
        if self._links_error:
            self.status_label.setText(f"Cannot read links file: {self._links_error}")
        # A link taken out of the box leaves the batch too, unless a worker is
        # already on it.
        if self.manager.active:
            self.jobs.extend(job for left in prior.values() for job in left
                             if job.job_id in self._submitted
                             and job.status not in TERMINAL and not self.manager.withdraw(job.job_id))
        self.count_label.setText(self._count_text(len(self.jobs), playlists))
        self._render_jobs()
        self._feed_running_batch()

    def _add_job(self, prior: dict[str, list[DownloadJob]], placed: set[tuple[str, str]],
                 url: str, title: str = "", **extra: Any) -> None:
        """Append one job, keeping the existing one for a URL already queued.

        A video in two playlists is saved into the folder of each, or only once
        when playlists get no folder.

        The same object is reused rather than copied: a worker thread may be
        downloading it right now, and its job id is how its progress finds its
        way back to the right card.
        """
        folders = self.playlist_folder_check.isChecked()
        folder = extra.get("playlist_title", "") if folders else ""
        if (url, folder) in placed:
            return
        placed.add((url, folder))
        same = prior.get(url, [])
        # A followed channel's upload is a plain link whose job got the channel's folder.
        old = next((job for job in same if not folders or job.playlist_title == folder
                    or not (folder or job.playlist_url)), None)
        if old is not None:
            same.remove(old)
            for field, value in extra.items():
                if value:                      # only fill blanks; never undo what a download learned
                    setattr(old, field, value)
            if title and not old.title:
                old.title = title
            self.jobs.append(old)
            return
        job_id = self._next_job_id
        self._next_job_id += 1
        status = "Queued" if is_queueable(url) else "Invalid"
        self.jobs.append(DownloadJob(job_id, url, title=title, status=status, **extra))

    def _feed_running_batch(self) -> None:
        """Hand anything newly queued to a batch that is already downloading."""
        if not self.manager.active:
            return
        # A playlist or Spotify link dropped in mid-batch has to be read before
        # there is anything to add; the reload it finishes with lands back here.
        if self._playlist_worker is None and self._playlist_candidates():
            self._expand_playlists_then_start()
            return
        fresh = [job for job in self.jobs
                 if job.status == "Queued" and is_queueable(job.url)
                 and job.job_id not in self._submitted]
        if not fresh:
            return
        if self.manager.submit(fresh, self._config()):
            self._submitted.update(job.job_id for job in fresh)
            self.logger.info("Added %d link(s) to the running batch", len(fresh))
            self.status_label.setText(
                f"Added {len(fresh)} to the batch — {self._active_count()} still to go")

    @staticmethod
    def _count_text(videos: int, expanded: int) -> str:
        text = f"{videos} video{'s' if videos != 1 else ''}" if videos else ""
        if expanded:
            text += f" from {expanded} playlist{'s' if expanded != 1 else ''}"
        return text

    # --------------------------------------------------------------- queue
    @staticmethod
    def _passes_filter(job: DownloadJob, name: str) -> bool:
        if name == "Active":
            return job.status in {"Queued", "Downloading", "Waiting"}
        if name == "Done":
            return job.status in {"Completed", "Skipped"}
        if name == "Failed":
            return job.status in RETRYABLE
        return True

    def _render_jobs(self) -> None:
        """Rebuild the card list. One list item per job, all of them painted."""
        self.jobs_by_id = {job.job_id: job for job in self.jobs}
        self.jobs_list.setUpdatesEnabled(False)
        self.jobs_list.clear()
        self._card_rows.clear()
        for job in self.jobs:
            if not self._passes_filter(job, self.queue_filter):
                continue
            item = QListWidgetItem()
            item.setData(Qt.ItemDataRole.UserRole, job.job_id)
            self._card_rows[job.job_id] = self.jobs_list.count()
            self.jobs_list.addItem(item)
        self.jobs_list.setUpdatesEnabled(True)
        self._update_summary()

    def repaint_job(self, job_id: int) -> None:
        """Redraw one card, if it is in the list the filter is showing."""
        row = self._card_rows.get(job_id)
        if row is None:
            return
        self.jobs_list.update(self.jobs_list.model().index(row, 0))

    def _sync_row(self, job: DownloadJob) -> None:
        """Repaint one card, without touching the rest of the list."""
        self.jobs_by_id[job.job_id] = job
        if not self._passes_filter(job, self.queue_filter):
            # It no longer belongs in the view this filter shows.
            if job.job_id in self._card_rows:
                self._refresh_timer.start()
            return
        if job.job_id not in self._card_rows:
            self._refresh_timer.start()     # newly matches the filter
            return
        self.repaint_job(job.job_id)

    def _update_summary(self) -> None:
        # One pass: this runs on every status event, of which a long playlist
        # produces thousands.
        tally: Counter[str] = Counter(job.status for job in self.jobs)
        completed, downloading = tally["Completed"], tally["Downloading"]
        queued = tally["Queued"] + tally["Waiting"]
        failed, skipped = tally["Failed"], tally["Skipped"]
        total = len(self.jobs)
        done = completed + skipped + failed
        look = failed + tally["Cancelled"]
        parts = [f"{completed + skipped} saved" if completed + skipped else "", f"{downloading} on the way" if downloading else "",
                 f"{queued} in line" if queued else "", f"{look} need{'s' if look == 1 else ''} a look" if look else ""]
        self.summary_label.setText(", ".join(filter(None, parts)) or "Paste a link to begin.")
        counts = {"All": total, "Active": downloading + queued,
                  "Done": completed + skipped, "Failed": look}
        for name, chip in self.filter_buttons.items():
            chip.setText(f"{FILTER_NAMES[name]}  {counts[name]}" if counts[name] else FILTER_NAMES[name])
            chip.setChecked(name == self.queue_filter)
        self.batch_bar.setVisible(bool(total))
        self.batch_bar.setValue(int(done / total * 1000) if total else 0)
        self.empty_label.setVisible(not self.jobs_list.count())
        if not total:
            self.empty_label.setText(EMPTY_QUEUE)
        elif not self.jobs_list.count():
            self.empty_label.setText(f"Nothing under “{FILTER_NAMES[self.queue_filter]}” right now.")
        self.play_done_btn.setEnabled(bool(counts["Done"]))
        self.clear_done_btn.setEnabled(bool(counts["Done"]) and not self.manager.active)
        self.retry_btn.setEnabled(bool(tally.keys() & RETRYABLE))
        self.retry_btn.setText(f"Try {look} again" if look > 1 else "Try again")
        # Start is only dead when there is genuinely nothing waiting.
        self.start_btn.setEnabled(bool(queued) or not self.manager.active)

    def _active_count(self) -> int:
        return sum(job.status in {"Queued", "Downloading", "Waiting"} for job in self.jobs)

    def _set_filter(self, name: str) -> None:
        self.queue_filter = name
        self._render_jobs()

    def _clear_finished(self) -> None:
        if self.manager.active:
            return
        keep = [job for job in self.jobs if job.status not in {"Completed", "Skipped"}]
        if len(keep) == len(self.jobs):
            return
        # The links box is the source of truth for what is queued, so the
        # finished entries have to leave it too or the next reload brings
        # them straight back.
        self._drop_from_sources([job for job in self.jobs if job.status in {"Completed", "Skipped"}])
        self.jobs = keep
        self._render_jobs()

    def _drop_from_sources(self, jobs: list[DownloadJob]) -> None:
        """Remove jobs' links from the box and the links file's list, and from the expansions they came from."""
        folders = self.playlist_folder_check.isChecked()
        places = {(job.url, job.playlist_title if folders else "") for job in jobs}
        gone = {job.url for job in jobs if not (folders and job.playlist_url)}
        for url, entries in list(self._expanded.items()):
            remaining = [e for e in entries if (e.url, e.playlist_title if folders else "") not in places]
            if not remaining:
                self._expanded.pop(url, None)
                gone.add(url)
            else:
                self._expanded[url] = remaining
        self._cleared_links |= gone
        kept_lines = []
        for line in self.direct_edit.toPlainText().splitlines():
            links = parse_urls(line)
            left = [link for link in links if link not in gone]
            if left or not links:
                kept_lines.append(line if left == links else " ".join(left))
        self.direct_edit.blockSignals(True)
        self.direct_edit.setPlainText("\n".join(kept_lines))
        self.direct_edit.blockSignals(False)

    def _remove_jobs(self, jobs: list[DownloadJob]) -> None:
        if self.manager.active or not jobs:
            return
        self._drop_from_sources(jobs)
        gone = {job.job_id for job in jobs}
        self.jobs = [job for job in self.jobs if job.job_id not in gone]
        self._render_jobs()

    def _selected_jobs(self) -> list[DownloadJob]:
        picked = [self.jobs_by_id.get(item.data(Qt.ItemDataRole.UserRole))
                  for item in self.jobs_list.selectedItems()]
        return [job for job in picked if job is not None]

    def card_action(self, job: DownloadJob, action: str) -> None:
        """The button painted on a card was clicked."""
        if action == "Retry":
            self._retry_jobs([job])
        elif action == "Play":
            self._play_jobs([job])
        elif action == "Open":
            self._reveal(job.output_path)

    def _card_double_clicked(self, item: QListWidgetItem) -> None:
        job = self.jobs_by_id.get(item.data(Qt.ItemDataRole.UserRole))
        if job is None:
            return
        if self._file_item(job.output_path, job.title, job.url, job.thumbnail) is not None:
            self._play_jobs([job])
        elif job.output_path:
            self._reveal(job.output_path)
        elif is_basic_url(job.url):
            QDesktopServices.openUrl(QUrl(job.url))

    def _reveal(self, path: str) -> None:
        target = Path(path)
        if not path or not target.exists():
            QMessageBox.information(self, "Not found",
                                    "That file is no longer where it was saved.")
            return
        QDesktopServices.openUrl(QUrl.fromLocalFile(str(target.parent)))

    def _job_menu(self, point: Any) -> None:
        item = self.jobs_list.itemAt(point)
        if item is None:
            return
        job = self.jobs_by_id.get(item.data(Qt.ItemDataRole.UserRole))
        if job is None:
            return
        selected = self._selected_jobs() or [job]
        if job not in selected:
            selected = [job]
        menu = QMenu(self)
        self._add_play_actions(menu, [self._job_item(j) for j in selected])
        if job.output_path:
            menu.addAction("Open containing folder", lambda: self._reveal(job.output_path))
        if is_basic_url(job.url):
            menu.addAction("Open the source page", lambda: QDesktopServices.openUrl(QUrl(job.url)))
        menu.addAction("Copy link", lambda: QApplication.clipboard().setText(job.url))
        if len(selected) == 1 and self._can_clip(job):
            menu.addAction("Save only a part…", lambda: self._clip(job))
        if job.error:
            menu.addAction("Copy the error", lambda: QApplication.clipboard().setText(job.error))
        retryable = [j for j in selected if j.status in RETRYABLE]
        if retryable and not self.manager.active:
            menu.addSeparator()
            menu.addAction(f"Try {len(retryable)} again" if len(retryable) > 1 else "Try again",
                           lambda: self._retry_jobs(retryable))
        if not self.manager.active:
            menu.addSeparator()
            menu.addAction(f"Remove {len(selected)} from the queue" if len(selected) > 1
                           else "Remove from the queue", lambda: self._remove_jobs(selected))
        menu.exec(self.jobs_list.viewport().mapToGlobal(point))

    # ---------------------------------------------------------------- clips
    @staticmethod
    def _can_clip(job: DownloadJob) -> bool:
        return job.status not in {"Downloading", "Waiting", "Invalid"} and not looks_like_spotify(job.url)

    def _clip_selected(self) -> None:
        jobs = self._selected_jobs() or (self.jobs if len(self.jobs) == 1 else [])
        if len(jobs) != 1:
            self.status_label.setText("Click one card first, then “Only a part…”.")
        elif self._expands(jobs[0].url) and jobs[0].url not in self._not_playlists:
            self.status_label.setText("That link is a playlist. Pick one of its videos once it is read.")
        elif not self._can_clip(jobs[0]):
            self.status_label.setText("Wait until that download has finished.")
        else:
            self._clip(jobs[0])

    def _clip(self, job: DownloadJob) -> None:
        dialog = ClipDialog(self, job.title or job.url, job.clip)
        if dialog.exec() != QDialog.DialogCode.Accepted or dialog.clip == job.clip:
            return
        job.clip = dialog.clip
        if job.status != "Queued":         # one already waiting in a batch must not be handed over twice
            self._requeue(job)
        self._sync_row(job)
        self._update_summary()
        self.status_label.setText(f"Only {clip_label(job.clip)} will be saved. Press Start download."
                                  if job.clip else "The whole video will be saved.")

    # ------------------------------------------------------------ following
    def _new_uploads(self, uploads: list) -> None:
        """The channels followed have something new."""
        self._show_news_count()
        names = ", ".join(dict.fromkeys(name for name, _upload in uploads))
        text = f"New from {names}" if len(uploads) == 1 else f"{len(uploads)} new from {names}"
        if self.isVisible():
            self.status_label.setText(text)
        elif self.tray:
            self._tray_about = "Following"
            self.tray.showMessage(text, "\n".join(upload.title for _name, upload in uploads[:4]),
                                  QSystemTrayIcon.MessageIcon.Information, 10000)

    def _show_news_count(self) -> None:
        count = self.following.news_count
        self.news_badge.setText(str(count))
        self.news_badge.setVisible(bool(count))
        self.nav["Following"].setAccessibleName(f"Following, {count} new" if count else "Following")

    def _download_uploads(self, uploads: list, automatic: bool) -> None:
        """Queue and start (channel, upload) pairs, leaving the rest of the queue as it is."""
        self._show_news_count()
        if automatic and not find_ffmpeg(self.ffmpeg_edit.text().strip()):
            return                      # nobody may be there to answer; asked for at the next Start
        if not automatic and not self._require_ffmpeg():
            return
        known = set(self._collect_urls())
        fresh = [upload.url for _name, upload in uploads if upload.url not in known]
        if fresh:
            self._append_direct("\n".join(fresh))
            self._reload_links()
        named = {upload.url: (name, upload) for name, upload in uploads}
        jobs = []
        for job in self.jobs:
            if job.url not in named or job.status not in {"Queued", *RETRYABLE}:
                continue
            if job.playlist_url and self.playlist_folder_check.isChecked():
                continue                # meant for its own playlist's folder
            name, upload = named[job.url]
            job.title, job.playlist_title = job.title or upload.title, name
            job.thumbnail = job.thumbnail or upload.thumbnail
            jobs.append(job)
        jobs = [job for job in jobs if job.job_id not in self._submitted]
        for job in jobs:
            if job.status in RETRYABLE:
                self._requeue(job)
        if jobs:
            self._launch(jobs)

    # --------------------------------------------------------------- player
    def player_window(self) -> Any:
        """The player, made the first time it is needed.

        QtMultimedia and its FFmpeg are only loaded here, so starting the app
        costs nothing for someone who never plays anything.
        """
        if self._player is None:
            from player import PlayerWindow
            self._player = PlayerWindow(self.logger, self._player_volume, app_icon(),
                                        lambda: find_ffmpeg(self.ffmpeg_edit.text().strip()), self._player_equalizer)
            self._player.volume_changed.connect(self._player_volume_changed)
            self._player.equalizer_changed.connect(self._player_equalizer_changed)
            self._player.file_replaced.connect(self._file_replaced)
            self._player.download_requested.connect(self._download_from_player)
            self._player.changed.connect(self._show_playing)
        return self._player

    def _download_from_player(self, url: str, title: str) -> None:
        """The player's Download button: queue what is streaming and start it."""
        if url not in set(self._collect_urls()):
            self._append_direct(url)
            self._reload_links()
        self.status_label.setText(f"Downloading “{title or url}”.")
        self._start()

    def _player_volume_changed(self, value: int) -> None:
        self._player_volume = value

    def _player_equalizer_changed(self, gains: str) -> None:
        self._player_equalizer = gains
        self._save_settings()

    def _file_replaced(self, old: str, new: str) -> None:
        """A download was converted for playback; point everything at the new file."""
        if old == new:
            return
        for job in self.jobs:
            if job.output_path == old:
                job.output_path = new
        changed = False
        for entry in self.history:
            if entry.get("output_path") == old:
                entry["output_path"] = new
                changed = True
        if changed:
            self._history_changed()

    def show_player(self) -> None:
        window = self.player_window()
        if window.isMinimized():
            window.showNormal()
        window.show()
        window.raise_()
        window.activateWindow()

    def play(self, items: list[PlayItem | None], replace: bool = False) -> None:
        picked = [item for item in items if item is not None]
        if not picked:
            return
        self.show_player()
        self.player_window().play_items(picked, replace=replace)

    def enqueue(self, items: list[PlayItem | None]) -> None:
        picked = [item for item in items if item is not None]
        if not picked:
            return
        added = self.player_window().enqueue(picked)
        self.status_label.setText(f"Added {added} to the player queue." if added
                                  else "Those are already in the player queue.")

    @staticmethod
    def _file_item(path: str, title: str, url: str = "", thumbnail: str = "") -> PlayItem | None:
        """A queue entry for a downloaded file, if it is media and still there."""
        if not path or not is_playable(path) or not Path(path).is_file():
            return None
        source = source_label(url) if url else ""
        name = Path(path).name
        return PlayItem(title=title or file_title(path), path=path, page_url=url, thumbnail=thumbnail,
                        subtitle=f"{source}  ·  {name}" if source else name)

    def _stream_item(self, url: str, title: str = "", thumbnail: str = "") -> PlayItem | None:
        """A queue entry that plays a link without downloading it.

        It follows the Format setting: with an audio format chosen, only the
        soundtrack is streamed, which is lighter and is what would be saved.
        A Spotify track is matched by a search, so it is always audio.
        """
        if not url or not is_queueable(url) or looks_like_spotify(url):
            return None
        return PlayItem(title=title or url, page_url=url, thumbnail=thumbnail,
                        audio_only=bool(self._audio_format()) or is_search_query(url),
                        subtitle=f"Streaming  ·  {source_label(url)}")

    def _job_item(self, job: DownloadJob) -> PlayItem | None:
        return (self._file_item(job.output_path, job.title, job.url, job.thumbnail)
                or self._stream_item(job.url, job.title, job.thumbnail))

    def _add_play_actions(self, menu: QMenu, items: list[PlayItem | None]) -> None:
        """Play / queue entries for a context menu, worded for what they will do."""
        picked = [item for item in items if item is not None]
        if not picked:
            return
        streams = sum(1 for item in picked if item.is_stream)
        verb = "Stream" if streams == len(picked) else "Play"
        count = f" {len(picked)} items" if len(picked) > 1 else ""
        menu.addAction(f"{verb}{count}", lambda: self.play(picked))
        menu.addAction(f"Add{count} to the player queue", lambda: self.enqueue(picked))
        menu.addSeparator()

    def _play_jobs(self, jobs: list[DownloadJob]) -> None:
        self.play([self._job_item(job) for job in jobs])

    def _play_finished(self) -> None:
        items = [self._file_item(job.output_path, job.title, job.url, job.thumbnail)
                 for job in self.jobs if job.status in {"Completed", "Skipped"}]
        if not any(items):
            self.status_label.setText("Nothing that has finished downloading can be played yet.")
            return
        self.play(items, replace=True)

    def _history_item(self, entry: dict[str, Any]) -> PlayItem | None:
        title, url, thumb = entry.get("title", ""), entry.get("url", ""), entry.get("thumbnail", "")
        return (self._file_item(entry.get("output_path", ""), title, url, thumb)
                or self._stream_item(url, title, thumb))

    def _history_menu(self, point: Any) -> None:
        entry = self.history_list.indexAt(point).data(Qt.ItemDataRole.UserRole)
        if not isinstance(entry, dict):
            return
        chosen = sorted(self.history_list.selectedItems(), key=self.history_list.row)
        entries = [item.data(Qt.ItemDataRole.UserRole) for item in chosen]
        if entry not in entries:
            entries = [entry]
        menu = QMenu(self)
        self._add_play_actions(menu, [self._history_item(e) for e in entries])
        path = entry.get("output_path", "")
        if path and Path(path).parent.exists():
            menu.addAction("Open containing folder",
                           lambda: QDesktopServices.openUrl(QUrl.fromLocalFile(str(Path(path).parent))))
        url = entry.get("url", "")
        if is_basic_url(url):
            menu.addAction("Open the source page", lambda: QDesktopServices.openUrl(QUrl(url)))
        if url:
            menu.addAction("Copy link", lambda: QApplication.clipboard().setText(url))
        if not menu.isEmpty():
            menu.exec(self.history_list.viewport().mapToGlobal(point))

    def _search_item(self, result: SearchResult) -> PlayItem | None:
        item = self._stream_item(result.url, result.title, result.thumbnail)
        if item is not None and result.uploader:
            item.subtitle = f"Streaming  ·  {result.uploader}"
        return item

    def _stream_search_results(self) -> None:
        self.play([self._search_item(result) for result in self._picked_results()])

    def _search_menu(self, point: Any) -> None:
        index = self.search_grid.indexAt(point)
        if not index.isValid():
            return
        here, results = self.search_results[index.row()], self._picked_results()
        if here not in results:
            results = [here]
        menu = QMenu(self)
        self._add_play_actions(menu, [self._search_item(result) for result in results])
        count = f" {len(results)}" if len(results) > 1 else ""
        menu.addAction(f"Download{count}", lambda: self._queue_results(results))
        if results[0].url.startswith("http"):
            menu.addAction("Open the source page", lambda: QDesktopServices.openUrl(QUrl(results[0].url)))
        menu.exec(self.search_grid.viewport().mapToGlobal(point))

    # ------------------------------------------------------------- actions
    def _audio_format(self) -> str:
        label = self.format_box.currentText()
        return next((codec for name, codec in FORMAT_CHOICES if name == label), "")

    def _subtitle_mode(self) -> str:
        label = self.subs_box.currentText()
        return next((mode for name, mode in SUBTITLE_CHOICES if name == label), "")

    def _config(self) -> DownloadConfig:
        return DownloadConfig(
            Path(self.output_edit.text()).expanduser(),
            self.quality_box.currentText(),
            self.mode_box.currentText(),
            self.workers_spin.value(),
            self.skip_check.isChecked(),
            self.ffmpeg_edit.text().strip(),
            self._audio_format(),
            self.bitrate_box.currentText().split()[0],
            self._subtitle_mode(),
            self.subs_lang_edit.text().strip() or DEFAULT_SUBTITLE_LANGS,
            self.subs_auto_check.isChecked(),
            self.playlist_check.isChecked(),
            self.playlist_limit_spin.value(),
            self.playlist_folder_check.isChecked(),
            self.pause_spin.value(),
            self.throttle_retry_spin.value(),
            video_codec=self._video_codec(),
        )

    def _video_codec(self) -> str:
        return self.codec_box.currentData() or DEFAULT_VIDEO_CODEC

    def _codec_changed(self, _index: int = 0) -> None:
        note = self.codec_box.currentData(Qt.ItemDataRole.ToolTipRole) or ""
        self.codec_note.setText(note)
        # Only H.264 is sure to play in the built-in player; say so for the rest.
        warn = self._video_codec() != "h264"
        theme.tone(self.codec_note, "warn" if warn else "")

    def _format_changed(self, _: str = "") -> None:
        codec = self._audio_format()
        audio = bool(codec)
        # Audio downloads have no picture, so the video codec does not apply.
        for widget in (self.codec_label, self.codec_box, self.codec_note):
            widget.setVisible(not audio)
        self.quality_box.setVisible(not audio)
        self.bitrate_box.setVisible(audio)
        self.bitrate_box.setEnabled(codec not in LOSSLESS_AUDIO)
        self.quality_label.setText("Music quality" if audio else "Video quality")
        self.format_hint.setVisible(audio)
        if audio:
            ext = AUDIO_FORMATS[codec]
            if find_ffmpeg(self.ffmpeg_edit.text().strip()):
                self.format_hint.setText(f"Saving as .{ext}")
            else:
                self.format_hint.setText(f".{ext} needs FFmpeg — not found")
        self._subtitles_changed()

    def _subtitles_changed(self, _: str = "") -> None:
        mode = self._subtitle_mode()
        audio = bool(self._audio_format())
        active = bool(mode) and not audio
        self.subs_box.setEnabled(not audio)
        for widget in (self.subs_lang_label, self.subs_lang_edit, self.subs_auto_check):
            widget.setEnabled(active)
        if audio:
            self.subs_hint.setText("Subtitles do not apply to audio-only downloads.")
            theme.tone(self.subs_hint)
            return
        if not mode:
            self.subs_hint.setText("")
            return
        has_ffmpeg = bool(find_ffmpeg(self.ffmpeg_edit.text().strip()))
        if mode in EMBED_SUBTITLE_MODES and not has_ffmpeg:
            self.subs_hint.setText("Embedding subtitles needs FFmpeg — not found.")
            theme.tone(self.subs_hint, "warn")
            return
        langs = subtitle_languages(self.subs_lang_edit.text().strip() or DEFAULT_SUBTITLE_LANGS)
        wanted = "every language offered" if "all" in langs else ", ".join(langs)
        if mode == "embed":
            text = f"Captions ({wanted}) become a subtitle track inside the MP4."
        elif mode == "file":
            text = f"Captions ({wanted}) are saved next to the video"
            text += " as .srt." if has_ffmpeg else " in whatever format the site offers (.srt needs FFmpeg)."
        else:
            text = f"Captions ({wanted}) are embedded in the MP4 and kept as .srt files."
        self.subs_hint.setText(text)
        theme.tone(self.subs_hint)

    def _require_ffmpeg(self) -> bool:
        """True when the batch may proceed; offers the download when it may not."""
        codec = self._audio_format()
        embedding = not codec and self._subtitle_mode() in EMBED_SUBTITLE_MODES
        if not codec and not embedding:
            return True
        if find_ffmpeg(self.ffmpeg_edit.text().strip()):
            return True
        need = f"Saving as {codec.upper()}" if codec else "Embedding subtitles"
        if not ffmpeg_setup.is_supported():
            QMessageBox.critical(self, "FFmpeg required",
                                 f"{need} needs FFmpeg. Install it and set its path in Settings.")
            return False
        if QMessageBox.question(
            self, "FFmpeg required",
            f"{need} needs FFmpeg, which was not found.\n\nDownload it now?",
        ) == QMessageBox.StandardButton.Yes:
            self._fetch_ffmpeg()
        return False

    def _start(self) -> None:
        if self._playlist_worker is not None:
            return
        self._reload_links()
        if self._links_error:
            QMessageBox.critical(self, "Cannot read links file", self._links_error)
            if not self.jobs:
                return
        if not self.jobs:
            QMessageBox.information(self, "Nothing to download", "Add at least one valid URL via the links file or the direct links box.")
            return
        if not self._require_ffmpeg():
            return
        # A playlist that could not be read, being offline say, gets another look.
        self._not_playlists -= {job.url for job in self.jobs if job.status in RETRYABLE}
        if self._expand_playlists_then_start():
            return
        self._start_pending()

    def _start_pending(self) -> None:
        for job in self.jobs:
            if job.status in RETRYABLE:
                self._requeue(job)
        pending = [j for j in self.jobs if j.status == "Queued" and is_queueable(j.url)
                   and j.job_id not in self._submitted]
        if not pending and self.manager.active:
            self.status_label.setText(f"Already downloading — {self._active_count()} still to go")
            return
        if not pending:
            QMessageBox.information(self, "Nothing to download", "Add at least one valid URL via the links file or the direct links box.")
            return
        self._launch(pending)

    # ----------------------------------------------------------- playlists
    def _playlists_changed(self, _checked: bool = False) -> None:
        on = self.playlist_check.isChecked()
        for widget in (self.playlist_limit_label, self.playlist_limit_spin, self.playlist_folder_check):
            widget.setEnabled(on)
        if on:
            limit = self.playlist_limit_spin.value()
            cap = "every video" if limit == 0 else f"the first {limit} videos"
            where = "its own subfolder" if self.playlist_folder_check.isChecked() else "the output folder"
            self.playlist_hint.setText(
                f"A playlist, channel or album link is read first and queued as {cap} it holds, "
                f"each one its own row with its own progress, saved into {where}. A post holding "
                f"several photos or clips, such as an Instagram carousel, comes down in full."
            )
        else:
            self.playlist_hint.setText(
                "One link, one file: a playlist link brings down a single video, and only the "
                "first item of a post that holds several."
            )
        # Called while the Settings tab is still being built, before the
        # bottom bar exists; the first real render comes right after.
        if hasattr(self, "retry_btn") and not self.manager.active:
            self._reload_links()

    def _incognito_changed(self, _checked: bool = False) -> None:
        on = self.incognito_check.isChecked()
        # Say plainly what it does and does not cover, rather than letting the
        # word "incognito" promise more than it delivers.
        self.incognito_hint.setText(
            "Downloads are not added to History while this is on. What is already "
            "in History stays until you clear it, and download.log still records "
            "activity so problems can be looked into."
            if on else
            "Every finished download is listed in History, with where its file went."
        )
        if hasattr(self, "history_count"):
            self._render_history()

    def _pacing_changed(self, _value: Any = None) -> None:
        pause, retries = self.pause_spin.value(), self.throttle_retry_spin.value()
        if pause > 0:
            text = (f"Each download waits about {pause:.2f}s between the requests it makes, "
                    f"which is what keeps a long batch from being throttled.")
        else:
            text = ("Requests go out as fast as they can, which a long batch of them tends to "
                    "earn a block for.")
        if retries:
            text += (f" A download turned away by the site gets {retries} more "
                     f"{'go' if retries == 1 else 'goes'}, and the whole batch holds off in "
                     f"between rather than burning through the queue.")
        else:
            text += " A download turned away by the site is reported as failed straight away."
        self.pacing_hint.setText(text)

    def _spotify_changed(self, _value: Any = None) -> None:
        on = self.spotify_check.isChecked()
        for widget in (self.spotify_source_label, self.spotify_source):
            widget.setEnabled(on)
        if on:
            where = self.spotify_source.currentText()
            self.spotify_hint.setText(
                f"Spotify streams are copy-protected, so nothing is taken from Spotify itself. "
                f"A track, album or playlist link is read for what is on it, and each track is "
                f"queued as the closest match on {where}."
            )
        else:
            self.spotify_hint.setText("Spotify links are left alone, and will fail as unsupported.")
        # A different source means different matches, so drop what was read.
        self._expanded = {url: entries for url, entries in self._expanded.items()
                          if not looks_like_spotify(url)}
        self._not_playlists = {url for url in self._not_playlists if not looks_like_spotify(url)}
        if hasattr(self, "retry_btn") and not self.manager.active:
            self._reload_links()

    def _playlist_limit_changed(self, _value: int = 0) -> None:
        # A different cap means a different set of videos, so what was read
        # earlier is no longer the answer.
        self._expanded.clear()
        self._not_playlists.clear()
        self._playlists_changed()

    def _expands(self, url: str) -> bool:
        """Whether this link may turn into several queue rows."""
        if looks_like_spotify(url):
            return self.spotify_check.isChecked()
        return self.playlist_check.isChecked() and looks_like_playlist(url)

    def _playlist_candidates(self) -> list[str]:
        """Collected links that may expand and have not been read yet."""
        return [url for url in self._collect_urls()
                if is_basic_url(url) and self._expands(url)
                and url not in self._expanded and url not in self._not_playlists]

    def _expand_playlists_then_start(self) -> bool:
        """Start reading the links that expand; True when the batch must wait."""
        candidates = self._playlist_candidates()
        if not candidates:
            return False
        worker = PlaylistWorker(candidates, self.playlist_limit_spin.value(),
                                self.spotify_source.currentData() or DEFAULT_MATCH_SOURCE, self.logger)
        worker.progressed.connect(self.status_label.setText)
        worker.finished_ok.connect(self._playlists_expanded)
        worker.finished.connect(worker.deleteLater)
        worker_threads.track(worker, worker.cancel.set)
        self._playlist_worker = worker
        self.start_btn.setEnabled(False)
        self.retry_btn.setEnabled(False)
        self.cancel_btn.setEnabled(True)
        self.status_label.setText(
            f"Reading {len(candidates)} link{'s' if len(candidates) != 1 else ''}…")
        worker.start()
        return True

    def _playlists_expanded(self, found: dict, problems: list, cancelled: bool) -> None:
        self._playlist_worker = None
        self.start_btn.setEnabled(True)
        self.cancel_btn.setEnabled(False)
        for url, entries in found.items():
            self._expanded[url] = entries
        # Links that turned out to be a single video, or could not be read at
        # all, are remembered so Start does not probe them again.
        for url in self._playlist_candidates():
            if url not in found:
                self._not_playlists.add(url)
        self._reload_links()
        if cancelled:
            self.status_label.setText("Cancelled while reading links.")
            return
        limit = self.playlist_limit_spin.value()
        cut_short = not 0 < limit <= MAX_LISTED and any(
            looks_like_spotify(url) and len(entries) == MAX_LISTED for url, entries in found.items())
        added = sum(len(entries) for entries in found.values())
        if added:
            self.status_label.setText(
                f"{len(found)} link{'s' if len(found) != 1 else ''} queued as {added} items.")
        if problems:
            self.logger.info("%d link(s) did not expand", len(problems))
            # A playlist that would not open quietly falls back to one video,
            # but a Spotify link that cannot be read has nothing to fall back
            # to, so say why before the job fails as an unsupported URL.
            stuck = next(((url, why) for url, why in problems if looks_like_spotify(url)), None)
            if stuck:
                self.status_label.setText(f"Could not read that Spotify link — {stuck[1]}")
        # A link dropped into a batch that is already running has nothing to
        # start: the reload above has already handed its videos over.
        if not self.manager.active:
            self._start_pending()
        if cut_short:
            self.status_label.setText(
                f"{self.status_label.text()}  Spotify shares only a playlist's first {MAX_LISTED} songs.")

    def _retry_failed(self) -> None:
        self._retry_jobs([j for j in self.jobs if j.status in RETRYABLE])

    def _requeue(self, job: DownloadJob) -> None:
        job.status, job.error, job.output_path = "Queued", "", ""
        job.note, job.media_count = "", 0
        job.progress, job.downloaded_bytes, job.total_bytes, job.speed, job.eta = 0.0, 0, None, None, None
        self._submitted.discard(job.job_id)
        self._sync_row(job)

    def _retry_jobs(self, jobs: list[DownloadJob]) -> None:
        jobs = [j for j in jobs if j.status in RETRYABLE and is_queueable(j.url)]
        if not jobs:
            return
        for job in jobs:
            self._requeue(job)
        self._update_summary()
        self._launch(jobs)

    def _launch(self, jobs: list[DownloadJob]) -> None:
        config = self._config()
        try:
            config.output_dir.mkdir(parents=True, exist_ok=True)
            if self.manager.submit(jobs, config):
                # A batch is already running, so these simply join it.
                self._submitted.update(job.job_id for job in jobs)
                self._update_summary()
                for job in jobs:
                    self._sync_row(job)
                self.status_label.setText(
                    f"Added {len(jobs)} to the batch — {self._active_count()} still to go")
                return
            self._submitted = {job.job_id for job in jobs}
            self.manager.start(jobs, config)
        except Exception as exc:
            QMessageBox.critical(self, "Unable to start", str(exc))
            return
        self._save_settings()
        self.cancel_btn.setEnabled(True)
        self.status_label.setText(f"Downloading {len(jobs)} item{'s' if len(jobs) != 1 else ''}…")
        for job in self.jobs:
            self._sync_row(job)
        # Keeps Start and Retry honest about what is still waiting; both stay
        # usable during a batch, because anything they queue now joins it.
        self._update_summary()

    def _cancel(self) -> None:
        if self._playlist_worker is not None:
            self._playlist_worker.cancel.set()
            self.cancel_btn.setEnabled(False)
            self.status_label.setText("Cancelling…")
            return
        self.manager.cancel()
        self.cancel_btn.setEnabled(False)
        self.status_label.setText("Cancelling…")

    # -------------------------------------------------------------- events
    def _poll_events(self) -> None:
        # Bounded on purpose: a large batch can queue events faster than they
        # can be drawn, and draining without limit would stop the window
        # repainting. Whatever is left waits for the next tick, 100ms away.
        try:
            for _ in range(EVENTS_PER_TICK):
                self._handle_event(self.events.get_nowait())
        except Empty:
            pass

    def _handle_event(self, event: dict[str, Any]) -> None:
        kind = event["type"]
        if kind == "engine_failure":
            # yt-dlp gave up on a link. A fix may already be out.
            if self.ytdlp_auto_check.isChecked():
                self._start_ytdlp_update(max_age=ytdlp_update.RETRY_AFTER_FAILURE)
            return
        if kind == "batch_complete":
            if self.manager.active:         # the next batch began before this arrived
                return
            self.cancel_btn.setEnabled(False)
            self._submitted.clear()
            self._write_history()
            failed = sum(j.status in RETRYABLE for j in self.jobs)
            completed = sum(j.status == "Completed" for j in self.jobs)
            self.status_label.setText(
                f"Finished. {failed} didn’t make it: press Try again." if failed else "All saved."
            )
            for job in self.jobs:
                self._sync_row(job)
            self._update_summary()
            if self.tray and not self.isVisible():
                self._tray_about = ""
                self.tray.showMessage("Video Batch Downloader", f"Batch finished: {completed} completed, {failed} failed.", QSystemTrayIcon.MessageIcon.Information, 5000)
            return
        if kind == "batch_status":
            return
        job_id = event.get("job_id")
        job = self.jobs_by_id.get(job_id)
        if job is None:
            return
        if kind == "metadata":
            job.title = event["title"]
            if event.get("thumbnail") and not job.thumbnail:
                job.thumbnail = event["thumbnail"]
                self.images.get(job.thumbnail)
        elif kind == "media_count":
            job.media_count = int(event.get("count") or 0)
        elif kind == "progress":
            job.downloaded_bytes, job.total_bytes = event["downloaded"], event["total"]
            job.speed, job.eta, job.progress = event["speed"], event["eta"], event["progress"]
        elif kind == "status":
            job.status, job.error, job.output_path = event["status"], event.get("error", ""), event.get("output_path", "")
            job.note = event.get("note", "")
            job.media_count = int(event.get("media_count") or 0)
            if job.status in TERMINAL:
                self._record_history(job)
            if job.status in {"Completed", "Skipped"} and not job.clip and self.following.downloaded(job.url):
                self._show_news_count()
            self._summary_timer.start()
        self._sync_row(job)

    # -------------------------------------------------------------- tools
    def _check_tools(self) -> None:
        # Only worth saying when something is wrong: a line reporting that the
        # app is working is just noise above every screen.
        broken = yt_dlp is None
        if broken:
            self.tool_label.setText(
                f"yt-dlp failed to load — {YT_DLP_IMPORT_ERROR}" if YT_DLP_IMPORT_ERROR
                else "yt-dlp is missing — downloads cannot run")
            self.tool_label.setToolTip(YT_DLP_IMPORT_ERROR)
            theme.tone(self.tool_label, "bad")
            self.logger.error("yt-dlp import failed: %s", YT_DLP_IMPORT_ERROR)
        self.tool_label.setVisible(broken)
        self._update_ffmpeg_status()

    def _update_ffmpeg_status(self) -> None:
        """Report where FFmpeg resolved to, in Settings rather than the header."""
        if not hasattr(self, "ffmpeg_status"):
            return
        ffmpeg = find_ffmpeg(self.ffmpeg_edit.text().strip())
        if ffmpeg:
            # Say when it is the copy that came with the app, so nobody goes
            # looking for a download they do not need.
            bundled = ffmpeg_setup.installed_ffmpeg()
            where = "Using the bundled FFmpeg" if bundled and Path(ffmpeg) == Path(bundled) \
                else f"Using {ffmpeg}"
            self.ffmpeg_status.setText(f"{where}  —  {ffmpeg}" if "bundled" in where else where)
            self.ffmpeg_status.setToolTip(ffmpeg)
            theme.tone(self.ffmpeg_status, "ok")
        else:
            self.ffmpeg_status.setText(
                "Not found — audio conversion is unavailable and separate video/audio streams may not merge."
            )
            self.ffmpeg_status.setToolTip("")
            theme.tone(self.ffmpeg_status, "warn")
        if hasattr(self, "ffmpeg_get_btn"):
            self.ffmpeg_get_btn.setText("Download" if not ffmpeg else "Re-download")
            self.ffmpeg_get_btn.setToolTip(
                "Replace the bundled FFmpeg with the latest build from gyan.dev" if ffmpeg
                else "Fetch a static FFmpeg build from gyan.dev into the app folder")

    def _browse_output(self) -> None:
        path = QFileDialog.getExistingDirectory(self, "Choose output folder", self.output_edit.text())
        if path:
            self.output_edit.setText(path)

    def _fetch_ffmpeg(self, _checked: bool = False) -> None:
        if self._ffmpeg_fetcher is not None:
            return
        existing = find_ffmpeg(self.ffmpeg_edit.text().strip())
        if existing and QMessageBox.question(
            self, "FFmpeg already available",
            f"FFmpeg was found at:\n{existing}\n\nDownload another copy anyway?",
        ) != QMessageBox.StandardButton.Yes:
            return
        version = ffmpeg_setup.latest_version()
        label = f"FFmpeg {version}" if version else "FFmpeg"
        if QMessageBox.question(
            self, "Download FFmpeg",
            f"Download {label} (about 115 MB) from gyan.dev into:\n{ffmpeg_setup.install_dir()}\n\n"
            "The archive is checked against the SHA-256 published alongside it. Continue?",
        ) != QMessageBox.StandardButton.Yes:
            return

        dialog = QProgressDialog("Downloading FFmpeg…", "Cancel", 0, 100, self)
        dialog.setWindowTitle("Download FFmpeg")
        dialog.setAutoClose(False)
        dialog.setAutoReset(False)
        dialog.setMinimumDuration(0)
        dialog.setValue(0)
        # No Qt parent: window teardown must never destroy it mid-download.
        fetcher = FFmpegFetcher()
        worker_threads.track(fetcher, fetcher.cancel.set)
        fetcher.finished.connect(fetcher.deleteLater)
        dialog.canceled.connect(fetcher.cancel.set)
        fetcher.progressed.connect(self._ffmpeg_progress)
        fetcher.succeeded.connect(self._ffmpeg_done)
        fetcher.failed.connect(self._ffmpeg_failed)
        self._ffmpeg_dialog, self._ffmpeg_fetcher = dialog, fetcher
        self.ffmpeg_get_btn.setEnabled(False)
        fetcher.start()
        dialog.show()

    def _ffmpeg_progress(self, done: int, total: int) -> None:
        if not self._ffmpeg_dialog:
            return
        if total:
            self._ffmpeg_dialog.setValue(int(done / total * 100))
            self._ffmpeg_dialog.setLabelText(f"Downloading FFmpeg…  {format_bytes(done)} / {format_bytes(total)}")
        else:
            self._ffmpeg_dialog.setLabelText(f"Downloading FFmpeg…  {format_bytes(done)}")

    def _finish_ffmpeg_fetch(self) -> None:
        if self._ffmpeg_dialog:
            self._ffmpeg_dialog.close()
        self._ffmpeg_dialog = None
        self._ffmpeg_fetcher = None
        self.ffmpeg_get_btn.setEnabled(True)
        self._check_tools()
        self._format_changed()

    def _ffmpeg_done(self, path: str) -> None:
        self._finish_ffmpeg_fetch()
        self.logger.info("FFmpeg installed at %s", path)
        self.status_label.setText(f"FFmpeg ready at {path}")
        QMessageBox.information(self, "FFmpeg ready", f"FFmpeg was installed at:\n{path}")

    def _ffmpeg_failed(self, message: str) -> None:
        self._finish_ffmpeg_fetch()
        if not message:
            self.status_label.setText("FFmpeg download cancelled")
            return
        self.logger.error("FFmpeg download failed: %s", message)
        QMessageBox.critical(self, "FFmpeg download failed", message)

    def _browse_ffmpeg(self) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Locate ffmpeg", "", "FFmpeg (ffmpeg.exe ffmpeg);;All files (*.*)")
        if path:
            self.ffmpeg_edit.setText(path)
            self._check_tools()
            self._format_changed()

    def _mode_changed(self, _: str = "") -> None:
        self.workers_spin.setEnabled(self.mode_box.currentText() == "Parallel")

    # ---------------------------------------------------------- persistence
    def _load_settings(self) -> dict[str, Any]:
        try:
            data = json.loads(SETTINGS_FILE.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return {}
        return clean_settings(data)

    def _save_settings(self) -> None:
        data = {
            "output_folder": self.output_edit.text(),
            "quality": self.quality_box.currentText(),
            "video_codec": self._video_codec(),
            "format": self.format_box.currentText(),
            "audio_quality": self.bitrate_box.currentText().split()[0],
            "subtitles": self.subs_box.currentText(),
            "subtitle_langs": self.subs_lang_edit.text().strip() or DEFAULT_SUBTITLE_LANGS,
            "subtitle_auto": self.subs_auto_check.isChecked(),
            "mode": self.mode_box.currentText(),
            "workers": self.workers_spin.value(),
            "skip_existing": self.skip_check.isChecked(),
            "playlists": self.playlist_check.isChecked(),
            "playlist_limit": self.playlist_limit_spin.value(),
            "playlist_folders": self.playlist_folder_check.isChecked(),
            "request_pause": self.pause_spin.value(),
            "rate_limit_retries": self.throttle_retry_spin.value(),
            "spotify": self.spotify_check.isChecked(),
            "spotify_source": self.spotify_source.currentData() or DEFAULT_MATCH_SOURCE,
            "incognito": self.incognito_check.isChecked(),
            "ffmpeg_path": self.ffmpeg_edit.text(),
            "search_limit": self.search_limit.value(),
            "player_volume": self._player_volume,
            "player_equalizer": self._player_equalizer,
            "tv_list": self.tv.path,
            "theme": self.settings.get("theme", "light"),
            "auto_update_ytdlp": self.ytdlp_auto_check.isChecked(),
            "check_app_updates": self.app_update_check.isChecked(),
            "last_app_update_check": self.settings.get("last_app_update_check", 0),
            "skipped_app_version": self.settings.get("skipped_app_version", ""),
        }
        try:
            save_text(SETTINGS_FILE, json.dumps(data, indent=2))
        except OSError as exc:
            self.logger.error("Failed to write settings: %s", exc)

    def _load_history(self) -> list[dict[str, Any]]:
        try:
            data = json.loads(HISTORY_FILE.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return []
        return clean_history(data)[-HISTORY_LIMIT:]

    def _reindex_history(self) -> None:
        """Rebuild the (url, status) -> position map used to update entries.

        Without it, recording a finished job meant scanning the whole history,
        which turns a long playlist into quadratic work.
        """
        self._history_index = {(entry.get("url", ""), entry.get("status", "")): position
                               for position, entry in enumerate(self.history)}

    def _history_changed(self) -> None:
        """Note that history moved on; the disk write and redraw are batched.

        A 500-video playlist finishes 500 jobs. Writing the file and rebuilding
        the table for each one is what used to wedge the app, so both wait for
        the run of completions to settle.
        """
        self._history_dirty = True
        self._history_stale = True
        self._history_timer.start()

    def _settle_history(self) -> None:
        if self._history_dirty:
            self._flush_history()
        if self._history_stale and self.tabs.currentIndex() == HISTORY_TAB:
            self._render_history()

    def _tab_changed(self, index: int) -> None:
        # The table is only worth rebuilding when someone is looking at it.
        if index == HISTORY_TAB and self._history_stale:
            self._render_history()

    @property
    def incognito(self) -> bool:
        return bool(getattr(self, "incognito_check", None)) and self.incognito_check.isChecked()

    def _record_history(self, job: DownloadJob) -> None:
        if self.incognito:
            return
        entry = {
            "url": job.url,
            "title": job.title,
            "status": job.status,
            "output_path": job.output_path,
            "error": job.error,
            "note": job.note,
            "playlist": job.playlist_title,
            "media_count": job.media_count,
            "downloaded_bytes": job.downloaded_bytes,
            "total_bytes": job.total_bytes,
            "thumbnail": job.thumbnail,
            "timestamp": datetime.datetime.now().isoformat(timespec="seconds"),
        }
        key = (job.url, job.status)
        position = self._history_index.get(key)
        if position is not None:
            self.history[position] = entry
        else:
            self._history_index[key] = len(self.history)
            self.history.append(entry)
        self._history_changed()

    def _write_history(self) -> None:
        if self.incognito:
            return
        self._flush_history()
        self._history_stale = True
        if self.tabs.currentIndex() == HISTORY_TAB:
            self._render_history()

    def _flush_history(self) -> None:
        if len(self.history) > HISTORY_LIMIT:
            # Keep the file, and the table built from it, to a workable size.
            self.history = self.history[-HISTORY_LIMIT:]
            self._reindex_history()
        try:
            save_text(HISTORY_FILE, json.dumps(self.history, indent=2))
        except OSError as exc:
            self.logger.error("Failed to write history: %s", exc)
        self._history_dirty = False

    def _render_history(self) -> None:
        self.history_list.clear()
        today, day_shown = datetime.date.today(), ""
        for entry in reversed(self.history):
            day = entry.get("timestamp", "")[:10]
            if day != day_shown:
                day_shown = day
                try:
                    date = datetime.date.fromisoformat(day)
                    name = {0: "Today", 1: "Yesterday"}.get((today - date).days, f"{date.day} {date:%B %Y}")
                except ValueError:
                    name = "Earlier"
                header = QListWidgetItem(name)
                header.setFlags(Qt.ItemFlag.NoItemFlags)
                header.setSizeHint(QSize(0, RowDelegate.HEADER))
                self.history_list.addItem(header)
            item = QListWidgetItem(entry.get("title") or entry.get("url", ""))
            item.setData(Qt.ItemDataRole.UserRole, entry)
            item.setToolTip("\n".join(filter(None, (entry.get("url"), entry.get("output_path") or entry.get("error")))))
            self.history_list.addItem(item)
        count = len(self.history)
        text = f"{count} download{'s' if count != 1 else ''}, ready to play again." if count else "What you save shows up here."
        self.history_count.setText(f"{text} Incognito is on, so new ones are left out." if self.incognito else text)
        theme.tone(self.history_count, "warn" if self.incognito else "")
        self.clear_history_btn.setEnabled(bool(count))

    def _open_history(self, entry: Any) -> None:
        if not isinstance(entry, dict):
            return
        path = entry.get("output_path", "")
        playable = self._file_item(path, entry.get("title", ""), entry.get("url", ""), entry.get("thumbnail", ""))
        if playable is not None:
            self.play([playable])
        elif path and Path(path).parent.exists():
            QDesktopServices.openUrl(QUrl.fromLocalFile(str(Path(path).parent)))

    def _clear_history(self) -> None:
        if not self.history:
            return
        answer = QMessageBox.question(self, "Clear history", "Remove all saved download history?")
        if answer != QMessageBox.StandardButton.Yes:
            return
        self.history = []
        self._reindex_history()
        self._flush_history()
        self._render_history()

    # ------------------------------------------------------- drag and drop
    def dragEnterEvent(self, event: QDragEnterEvent) -> None:
        if event.mimeData().hasUrls() or event.mimeData().hasText():
            event.acceptProposedAction()

    def dropEvent(self, event: QDropEvent) -> None:
        mime = event.mimeData()
        if mime.hasUrls():
            local = [u.toLocalFile() for u in mime.urls() if u.isLocalFile()]
            remote = [u.toString() for u in mime.urls() if not u.isLocalFile()]
            lists = [path for path in local if path.lower().endswith(".txt")]
            if lists:
                self._use_links_file(lists[0])
            elif local:                     # anything else, such as a video, is not a list of links
                self.status_label.setText("Drop a .txt file of links, or the links themselves.")
            if remote:
                self._append_direct(" ".join(remote))
        elif mime.hasText():
            self._append_direct(mime.text())
        self.tabs.setCurrentIndex(0)
        self._reload_links()
        event.acceptProposedAction()

    def _append_direct(self, text: str) -> None:
        current = self.direct_edit.toPlainText().rstrip()
        self.direct_edit.setPlainText((current + "\n" + text).strip() if current else text.strip())

    # ---------------------------------------------------------- tray/close
    def closeEvent(self, event: QCloseEvent) -> None:
        if self._exiting or self.tray is None:
            if self._confirm_exit():
                self._shutdown()
                event.accept()
                QApplication.instance().quit()
            else:
                event.ignore()
            return
        event.ignore()
        self.hide()
        self.tray.show()
        if not self._tray_hint_shown:
            self._tray_hint_shown = True
            self._tray_about = ""
            self.tray.showMessage("Still running", "Video Batch Downloader is in the system tray. Right-click the icon to show or exit.", QSystemTrayIcon.MessageIcon.Information, 4000)

    def _tray_activated(self, reason: QSystemTrayIcon.ActivationReason) -> None:
        if reason in (QSystemTrayIcon.ActivationReason.Trigger, QSystemTrayIcon.ActivationReason.DoubleClick):
            self._show_window()

    def _show_window(self) -> None:
        if self.tray:
            self.tray.hide()
        self.setWindowState(self.windowState() & ~Qt.WindowState.WindowMinimized)
        self.show()
        self.raise_()
        self.activateWindow()

    def answer(self, server: QLocalServer) -> None:
        """Starting the app again shows this window, or plays the files it was given."""
        self._server = server
        server.newConnection.connect(self._started_again)
        self._started_again()

    def _started_again(self) -> None:
        while (socket := self._server.nextPendingConnection()) is not None:
            if not socket.bytesAvailable():
                socket.waitForReadyRead(1000)
            try:
                files = json.loads(bytes(socket.readAll()))
            except ValueError:
                files = []
            socket.disconnected.connect(socket.deleteLater)
            socket.write(b"ok")
            socket.disconnectFromServer()
            items = [item for item in (self._file_item(str(path), "") for path in files) if item]
            if items:
                self.play(items)
            else:
                self._show_window()

    def _confirm_exit(self) -> bool:
        if not self.manager.active:
            return True
        answer = QMessageBox.question(self, "Exit", "A batch is running. Cancel and exit?")
        return answer == QMessageBox.StandardButton.Yes

    def _shutdown(self) -> None:
        if self.manager.active:
            self.manager.cancel()
        if self._player is not None:
            self._player.shutdown()
            self._player.close()
        # Every worker (search, playlist, FFmpeg, the player's resolvers and
        # conversion) is asked to stop and shares one time budget. One still
        # stuck in a network call is left running; main() then exits without
        # destroying it, which would otherwise abort the process.
        if not worker_threads.stop_all(3000):
            self.logger.warning("Exiting with %d worker(s) still busy", len(worker_threads.running()))
        while not self.events.empty():      # what finished while the workers were being stopped
            event = self.events.get_nowait()
            if event["type"] == "status":
                self._handle_event(event)
        self._save_settings()
        self._write_history()
        if self._server is not None:
            self._server.close()            # a copy started meanwhile was waiting for the files above
        if self.tray:
            self.tray.hide()

    def _exit_app(self) -> None:
        if self._exiting:
            return
        if not self._confirm_exit():
            return
        self._exiting = True
        self._shutdown()
        QApplication.instance().quit()


def configure_tls() -> None:
    # Qt's OpenSSL backend crashes once Python's own OpenSSL (ssl / yt-dlp) is loaded in-process;
    # the native backend has no such conflict. Falls through silently on non-Windows.
    if sys.platform == "win32" and "schannel" in QSslSocket.availableBackends():
        QSslSocket.setActiveBackend("schannel")


def instance_name() -> str:
    """The same for every copy that would share this one's settings and history files."""
    return "vbd-" + hashlib.sha1(f"{Path.home()}|{APP_DIR}".lower().encode("utf-8")).hexdigest()[:16]


def hand_over(files: list[str]) -> bool:
    """Pass the files to the copy that is already running. False when there is none, or it is closing."""
    socket = QLocalSocket()
    socket.connectToServer(instance_name())
    if not socket.waitForConnected(1000):
        return False
    if sys.platform == "win32":             # or its window would only flash in the taskbar
        ctypes.windll.user32.AllowSetForegroundWindow(-1)
    socket.write(json.dumps(files).encode("utf-8"))
    socket.waitForBytesWritten(1000)
    return socket.waitForReadyRead(15_000)  # it may still be starting itself


def main() -> None:
    enable_crash_log()
    for entry in drop_unresolvable_path_entries():
        setup_logger().warning("Ignoring PATH entry Windows will not resolve: %s", entry)
    app = QApplication(sys.argv)
    app.setApplicationName("Video Batch Downloader")
    app.setWindowIcon(app_icon())
    app.setQuitOnLastWindowClosed(False)
    files = [os.path.abspath(arg) for arg in sys.argv[1:]]
    if hand_over(files):
        return
    server = QLocalServer(app)
    server.setSocketOptions(QLocalServer.SocketOption.UserAccessOption)
    server.listen(instance_name())
    app._collector = GuiThreadCollector(app)   # before any download thread starts
    configure_tls()
    window = MainWindow()
    window.show()
    # Media files handed to the exe ("Open with", or dropped on its icon) go
    # straight to the player.
    window.play([MainWindow._file_item(path, "") for path in files])
    window.answer(server)
    code = app.exec()
    if worker_threads.running() or window.manager.active:
        # Settings and history are saved by now. Tearing Qt down would destroy
        # a QThread that is still running (a hard abort), and the interpreter
        # would wait on a download thread blocked in a socket read. Leave at
        # once instead.
        logging.shutdown()
        os._exit(code)
    sys.exit(code)


if __name__ == "__main__":
    main()
