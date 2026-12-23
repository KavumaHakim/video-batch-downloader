"""Background download service for the Video Batch Downloader GUI."""

from __future__ import annotations

import hashlib
import itertools
import logging
import os
import re
import subprocess
import threading
import time
from concurrent.futures import Future, ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path
from queue import Queue
from typing import Any, Callable, Iterable, Optional
from urllib.request import Request, urlopen

import aria2_setup
import fallback
import song_info
import transcode
import youtube_music
from media_files import VIDEO_EXTS, title_room

NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)

YT_DLP_IMPORT_ERROR = ""
try:
    import ytdlp_update

    # A yt-dlp downloaded since the app was built comes first; the bundled one
    # is the fallback. See ytdlp_update.py.
    yt_dlp = ytdlp_update.import_yt_dlp()
except Exception as _exc:  # The GUI shows the reason instead of a bare "missing".
    yt_dlp = None  # type: ignore[assignment]
    YT_DLP_IMPORT_ERROR = f"{_exc.__class__.__name__}: {_exc}"

# aria2's console line: "[#2089b0 400KiB/33MiB(1%) CN:16 DL:2.1MiB ETA:15s]".
ARIA2_READOUT = re.compile(
    r"\[#\w+ ([\d.]+)(\w*?)B/([\d.]+)(\w*?)B\(\d+%\)(?:.*?DL:([\d.]+)(\w*?)B)?(?:.*?ETA:((?:\d+[hms])+))?")
_UNITS = {"": 1, "Ki": 1024, "Mi": 1024 ** 2, "Gi": 1024 ** 3, "Ti": 1024 ** 4}


def parse_aria2_readout(line: str) -> Optional[dict[str, Any]]:
    """Bytes done, total, speed and ETA from one aria2 console line, or None."""
    match = ARIA2_READOUT.search(line)
    if not match or match[2] not in _UNITS or match[4] not in _UNITS:
        return None
    eta = sum(int(n) * {"h": 3600, "m": 60, "s": 1}[u] for n, u in re.findall(r"(\d+)([hms])", match[7] or ""))
    return {
        "downloaded_bytes": int(float(match[1]) * _UNITS[match[2]]),
        "total_bytes": int(float(match[3]) * _UNITS[match[4]]) or None,
        "speed": float(match[5]) * _UNITS.get(match[6], 1) if match[5] else None,
        "eta": eta if match[7] else None,
    }


def _watched_aria2(fd: Any, cmd: list[str], info_dict: dict[str, Any]) -> tuple[str, str, int]:
    """Run aria2c the way yt-dlp would, but report its progress as it goes.

    yt-dlp itself waits for aria2c in silence, so the row would sit at 0% and
    Cancel, which works by raising from a progress hook, could not stop it.
    """
    # yt-dlp turns the readout off when it runs quietly; it is the only progress aria2 gives.
    cmd = [cmd[0], "--show-console-readout=true"] + [c for c in cmd[1:] if not c.startswith("--show-console-readout")]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True,
                            creationflags=NO_WINDOW)
    latest: dict[str, Any] = {}

    def read() -> None:
        assert proc.stdout is not None
        for line in proc.stdout:            # text mode splits aria2's \r-updated line too
            latest.update(parse_aria2_readout(line) or {})

    reader = threading.Thread(target=read, daemon=True)
    reader.start()
    try:
        while proc.poll() is None:
            if latest:
                fd._hook_progress({"status": "downloading", "filename": info_dict.get("_filename"), **latest},
                                  info_dict)
            time.sleep(0.3)
    except BaseException:
        proc.kill()                         # a hook raised: the download was cancelled
        proc.wait()
        raise
    reader.join(2)
    return "", "", proc.returncode


# Only used when the progress patch is in: otherwise Cancel could not stop aria2.
ARIA2_WATCHED = False
if yt_dlp is not None:
    try:
        import importlib

        _aria2_fd = importlib.import_module(f"{yt_dlp.__name__}.downloader.external").Aria2cFD
        if callable(getattr(_aria2_fd, "_call_process", None)):
            _aria2_fd._call_process = _watched_aria2
            ARIA2_WATCHED = True
    except Exception:
        pass

# Set by the thread downloading a clip: FFmpeg fetches it, and yt-dlp waits for that in silence.
_clip_cancel = threading.local()
if yt_dlp is not None:
    try:
        _external = importlib.import_module(f"{yt_dlp.__name__}.downloader.external")

        class _StoppablePopen(_external.Popen):  # type: ignore[name-defined, misc]
            def wait(self, timeout: Optional[float] = None) -> int:
                cancel = getattr(_clip_cancel, "event", None)
                while cancel is not None and timeout is None:
                    try:
                        return super().wait(timeout=0.3)
                    except subprocess.TimeoutExpired:
                        if cancel.is_set():
                            self.kill()
                return super().wait(timeout)

        _external.Popen = _StoppablePopen
    except Exception:
        pass


@dataclass
class DownloadJob:
    job_id: int
    url: str
    title: str = ""
    status: str = "Queued"
    progress: float = 0.0
    downloaded_bytes: int = 0
    total_bytes: Optional[int] = None
    speed: Optional[float] = None
    eta: Optional[int] = None
    output_path: str = ""
    error: str = ""
    note: str = ""              # Non-fatal remark, e.g. subtitles were unavailable
    playlist_title: str = ""    # Set when the job came out of an expanded playlist
    playlist_url: str = ""
    playlist_index: int = 0
    media_count: int = 0        # >1 for a post holding several photos or clips
    thumbnail: str = ""         # artwork URL, when the source offered one
    converting: bool = False    # downloaded, and being turned into H.264
    clip: Optional[tuple[int, int]] = None      # save only from this second to that one
    all_clients: bool = False   # the quick YouTube lookup failed: let yt-dlp try them all
    page: str = ""              # what was downloaded for a search: the song it found


# Codec -> container extension yt-dlp writes after FFmpegExtractAudio.
AUDIO_FORMATS = {"mp3": "mp3", "m4a": "m4a", "opus": "opus", "wav": "wav", "flac": "flac"}
LOSSLESS_AUDIO = {"wav", "flac"}
# Audio formats that take a cover the way FFmpeg writes one (Ogg and WAV do not).
COVER_FORMATS = {"mp3", "m4a", "flac"}
# yt-dlp reports a failed external downloader as "aria2c exited with code N".
ARIA2_TROUBLE = re.compile(r"aria2c|external downloader", re.I)

# DownloadConfig.video_codec -> the yt-dlp filter that picks it ("any" has none).
# H.264 is the default because it plays on every PC; VP9 and AV1 are smaller
# for the same quality and go higher than 1080p, but need a graphics card that
# decodes them, or the picture stays black in many players.
VIDEO_CODEC_FILTERS = {
    "h264": "[vcodec~='^(avc|h264)']",
    "vp9": "[vcodec~='^vp0?9']",
    "av1": "[vcodec^=av01]",
    "any": "",
}
DEFAULT_VIDEO_CODEC = "h264"

# DownloadConfig.subtitle_mode values ("" leaves subtitles alone).
EMBED_SUBTITLE_MODES = {"embed", "both"}
KEEP_SUBTITLE_MODES = {"file", "both"}
DEFAULT_SUBTITLE_LANGS = "en"

# A missing caption track must never sink a download, so a failure that mentions
# subtitles is retried with subtitles turned off instead of being reported.
SUBTITLE_TROUBLE = re.compile(r"subtitle|caption|\.srt|\.vtt", re.IGNORECASE)
ANSI_ESCAPE = re.compile(r"\x1b\[[0-9;]*m")
NOTE_NO_SUBTITLES = "Subtitles were unavailable - downloaded without them"
NOTE_BACKUP = "yt-dlp failed, so the backup downloader (pytubefix) fetched this"
# Smallest gap between progress updates sent to the GUI, per job.
PROGRESS_INTERVAL = 0.15

# The site pushing back, rather than one video being unavailable. A long batch
# of searches is enough to earn this from YouTube: the watch page starts coming
# back incomplete, which leaves yt-dlp without the visitor data its playback
# token is bound to, and the media URLs then answer 403.
RATE_LIMITED = re.compile(
    r"HTTP Error 429|Too Many Requests|HTTP Error 403|Forbidden"
    r"|Sign in to confirm|not a bot|temporarily blocked|try again later",
    re.IGNORECASE,
)
# How long the whole batch holds off after each knock-back.
RATE_LIMIT_BACKOFF = (20.0, 60.0)

# URLs worth probing for a playlist. A false positive only costs one extraction
# that comes back as a single video, so these lean towards catching too much.
PLAYLIST_URL_HINTS = re.compile(
    r"[?&](?:list|playlist|album|set)=|/playlists?(?:/|$|\?)|/sets/|/albums?/"
    r"|/channels?/|/users?/|/c/|/@|/videos(?:/|$|\?)|/streams(?:/|$|\?)"
    r"|/shows?/|/series/|/collections?/|/podcasts?/",
    re.IGNORECASE,
)


def subtitle_languages(raw: str) -> list[str]:
    """Split a user-typed language list ("en, es" or "all") into yt-dlp codes."""
    langs = [part for part in re.split(r"[,;\s]+", raw.strip()) if part]
    return langs or [DEFAULT_SUBTITLE_LANGS]


def clean_error(message: Any) -> str:
    """Strip yt-dlp's ANSI colouring and its ERROR: prefix from a message."""
    text = ANSI_ESCAPE.sub("", str(message)).strip()
    return re.sub(r"^ERROR:\s*", "", text).strip()


@dataclass
class DownloadConfig:
    output_dir: Path
    quality: str = "Best available"
    mode: str = "Parallel"
    workers: int = 3
    skip_existing: bool = True
    ffmpeg_path: str = ""
    audio_format: str = ""       # "" = video; otherwise an AUDIO_FORMATS key
    audio_quality: str = "192"   # kbps, ignored for lossless codecs
    subtitle_mode: str = ""      # "" = none; "file", "embed" or "both"
    subtitle_langs: str = DEFAULT_SUBTITLE_LANGS
    subtitle_auto: bool = True   # also accept machine-generated captions
    playlists: bool = True       # expand playlist/channel links into their videos
    playlist_limit: int = 0      # videos taken per playlist; 0 = every one
    playlist_folders: bool = True  # save each playlist into its own subfolder
    request_pause: float = 0.75  # seconds between requests; 0 asks as fast as it can
    rate_limit_retries: int = 2  # goes at a throttled download before giving up
    video_codec: str = DEFAULT_VIDEO_CODEC  # a VIDEO_CODEC_FILTERS key; only h264 is certain, by converting

    @property
    def audio_only(self) -> bool:
        return bool(self.audio_format)

    @property
    def wants_h264(self) -> bool:
        return not self.audio_only and self.video_codec == "h264"

    @property
    def wants_subtitles(self) -> bool:
        # Subtitles only make sense for the video pipeline; an audio file has
        # nowhere to put them and the sidecar files would be orphans.
        return bool(self.subtitle_mode) and not self.audio_only

    @property
    def embeds_subtitles(self) -> bool:
        return self.wants_subtitles and self.subtitle_mode in EMBED_SUBTITLE_MODES

    @property
    def target_ext(self) -> str:
        return AUDIO_FORMATS.get(self.audio_format, "mp4") if self.audio_only else "mp4"


# --------------------------------------------------------------------- playlists
@dataclass
class PlaylistEntry:
    url: str
    title: str = ""
    playlist_title: str = ""
    playlist_url: str = ""
    playlist_index: int = 0
    thumbnail: str = ""
    watchable: bool = True      # False for a stream that has not finished, or a members-only video


def clip_seconds(text: str) -> Optional[int]:
    """"90", "1:30" or "1:02:03" in seconds; None when it is not a time."""
    if not re.fullmatch(r"\d{1,5}(:[0-5]?\d){0,2}", text.strip(), re.ASCII):
        return None
    total = 0
    for part in text.strip().split(":"):
        total = total * 60 + int(part)
    return total


def clip_time(seconds: int) -> str:
    hours, rest = divmod(seconds, 3600)
    return f"{hours}:{rest // 60:02}:{rest % 60:02}" if hours else f"{rest // 60}:{rest % 60:02}"


def clip_label(clip: tuple[int, int]) -> str:
    return "–".join(clip_time(second) for second in clip)


def looks_like_playlist(url: str) -> bool:
    """Cheap pre-check so plain video links are not probed over the network."""
    return bool(PLAYLIST_URL_HINTS.search(url))


def is_search_query(url: str) -> bool:
    """True for a yt-dlp search target such as ytsearch1:daft punk one more time.

    Spotify links are queued this way: the track name is known, the video that
    holds it is whatever the search turns up.
    """
    return bool(re.match(r"^[a-z]{2,12}search\d*:", url.strip(), re.IGNORECASE))


def safe_folder_name(name: str) -> str:
    """A playlist title trimmed down to something Windows accepts as a folder."""
    cleaned = re.sub(r"[<>:\"/\\|?*]", " ", name)
    cleaned = re.sub(r"[\x00-\x1f]", "", cleaned)
    cleaned = re.sub(r"\s+", " ", cleaned).strip(" .")
    return cleaned[:120] or "Playlist"


def _entry_url(entry: dict[str, Any]) -> str:
    for key in ("webpage_url", "original_url", "url"):
        value = entry.get(key)
        if value and str(value).startswith("http"):
            return str(value)
    return ""


def best_thumbnail(entry: dict[str, Any]) -> str:
    """Pick artwork near card size rather than the full-resolution original."""
    if entry.get("thumbnail"):
        return str(entry["thumbnail"])
    candidates = [t for t in (entry.get("thumbnails") or []) if isinstance(t, dict) and t.get("url")]
    if not candidates:
        return ""
    sized = sorted((t for t in candidates if t.get("width")),
                   key=lambda t: abs(int(t["width"]) - 320))
    return str((sized[0] if sized else candidates[-1])["url"])


def _flatten(entries: Iterable[Any], depth: int = 0) -> list[dict[str, Any]]:
    """Walk nested playlist results (a channel yields one playlist per tab)."""
    flat: list[dict[str, Any]] = []
    for entry in entries or ():
        if not isinstance(entry, dict):
            continue
        nested = entry.get("entries")
        if nested and depth < 3:
            flat.extend(_flatten(nested, depth + 1))
        else:
            flat.append(entry)
    return flat


def expand_playlist(
    url: str,
    logger: logging.Logger,
    limit: int = 0,
    cancel: Optional[threading.Event] = None,
) -> list[PlaylistEntry]:
    """Return the videos behind a playlist/channel URL, or [] if it is not one.

    Only titles and URLs are fetched (a flat extraction), so a 300-video
    playlist resolves in a couple of requests instead of 300.
    """
    if yt_dlp is None:
        raise RuntimeError("yt-dlp is not installed. Run: pip install -r requirements.txt")
    options: dict[str, Any] = {
        "quiet": True,
        "no_warnings": True,
        "color": "no_color",
        "extract_flat": "in_playlist",
        "skip_download": True,
        "noplaylist": False,
        "ignoreerrors": True,     # one dead entry must not cost us the rest
        "logger": logger,
    }
    if limit > 0:
        options["playlistend"] = limit
    try:
        with yt_dlp.YoutubeDL(options) as ydl:
            info = ydl.extract_info(url, download=False)
        if info is None:            # ignoreerrors swallows a page that cannot be read at all
            raise RuntimeError("That link could not be read. It may be private, or you may be offline.")
    except Exception as exc:
        if not (fallback.available() and fallback.is_youtube_playlist(url)):
            raise
        logger.warning("yt-dlp could not read %s, trying %s: %s", url, fallback.NAME, clean_error(exc))
        try:
            title, found = fallback.expand_playlist(url, limit)
        except Exception as backup_exc:
            raise RuntimeError(f"{clean_error(exc)} (backup: {backup_exc})") from exc
        return [PlaylistEntry(url=video_url, title=video_title, playlist_title=title,
                              playlist_url=url, playlist_index=index)
                for index, (video_url, video_title) in enumerate(found, 1)]
    if not info or info.get("_type") != "playlist":
        return []

    playlist_title = str(info.get("title") or info.get("id") or "Playlist")
    playlist_url = str(info.get("webpage_url") or url)
    entries: list[PlaylistEntry] = []
    seen: set[str] = set()
    for position, entry in enumerate(_flatten(info.get("entries")), 1):
        if cancel is not None and cancel.is_set():
            break
        entry_url = _entry_url(entry)
        if not entry_url or entry_url in seen:
            continue
        seen.add(entry_url)
        entries.append(PlaylistEntry(
            url=entry_url,
            title=str(entry.get("title") or ""),
            playlist_title=playlist_title,
            playlist_url=playlist_url,
            playlist_index=int(entry.get("playlist_index") or position),
            thumbnail=best_thumbnail(entry),
            watchable=entry.get("live_status") not in {"is_upcoming", "is_live"}
            and entry.get("availability") not in {"subscriber_only", "premium_only", "needs_auth", "private"}
            and entry.get("title") not in {"[Private video]", "[Deleted video]"},
        ))
        if limit > 0 and len(entries) >= limit:
            break
    return entries


class DownloadManager:
    """Runs yt-dlp jobs off the GUI thread and emits plain dictionaries."""

    def __init__(self, event_queue: Queue[dict[str, Any]], logger: logging.Logger) -> None:
        self.event_queue = event_queue
        self.logger = logger
        self.cancel_event = threading.Event()
        self._executor: Optional[ThreadPoolExecutor] = None
        self._lock = threading.Lock()
        # Shares the lock, so "is the batch still running" and "how much work
        # is outstanding" are always decided together.
        self._idle = threading.Condition(self._lock)
        self._pending = 0
        self._active = False
        self._futures: dict[int, Future[None]] = {}    # job id -> its place in the running batch
        # Being throttled is a fact about this connection, not about one video,
        # so the pause it earns applies to every worker.
        self._cooldown_lock = threading.Lock()
        self._cooldown_until = 0.0
        # Called from a worker thread when yt-dlp itself fails on a link, so
        # the app can look for a newer yt-dlp.
        self.on_engine_failure: Optional[Callable[[str], None]] = None

    @property
    def active(self) -> bool:
        with self._lock:
            return self._active

    def start(self, jobs: list[DownloadJob], config: DownloadConfig) -> None:
        if yt_dlp is None:
            raise RuntimeError("yt-dlp is not installed. Run: pip install -r requirements.txt")
        if self.active:
            raise RuntimeError("A download batch is already running.")
        if config.audio_only and not find_ffmpeg(config.ffmpeg_path):
            raise RuntimeError(
                f"Converting to {config.audio_format.upper()} needs FFmpeg, which was not found. "
                "Install FFmpeg and put it on PATH, or set the FFmpeg path in Settings."
            )
        if config.embeds_subtitles and not find_ffmpeg(config.ffmpeg_path):
            raise RuntimeError(
                "Embedding subtitles needs FFmpeg, which was not found. Install FFmpeg and put it "
                "on PATH, set the FFmpeg path in Settings, or save subtitles as separate files."
            )

        config.output_dir.mkdir(parents=True, exist_ok=True)
        self.cancel_event.clear()
        with self._cooldown_lock:
            self._cooldown_until = 0.0
        max_workers = 1 if config.mode == "Sequential" else max(1, min(config.workers, 5))
        with self._lock:
            self._active = True
            self._pending = 0
            self._futures.clear()
            self._executor = ThreadPoolExecutor(max_workers=max_workers, thread_name_prefix="yt-dlp")
        self.submit(jobs, config)
        threading.Thread(target=self._wait_for_batch, daemon=True).start()

    def submit(self, jobs: list[DownloadJob], config: DownloadConfig) -> bool:
        """Hand more work to a batch that is already running.

        Returns False when there is no batch to add to, so the caller can
        start one instead. Links dropped in mid-batch arrive this way.
        """
        if not jobs:
            return self.active
        with self._lock:
            if not self._active or self._executor is None:
                return False
            # Counted before submitting, so the waiter cannot see zero
            # outstanding work in the gap and call the batch finished.
            self._pending += len(jobs)
            for job in jobs:
                self._futures[job.job_id] = self._executor.submit(self._run_job, job, config)
        return True

    def withdraw(self, job_id: int) -> bool:
        """Take a job out of the running batch. False when a worker already has it."""
        with self._lock:
            future = self._futures.get(job_id)
            if future is None or not future.cancel():
                return False
            self._pending -= 1
            self._idle.notify_all()
        return True

    def _run_job(self, job: DownloadJob, config: DownloadConfig) -> None:
        try:
            self._download_one(job, config)
        except Exception:  # Defensive: each job should report its own failure.
            self.logger.exception("Unexpected worker failure on %s", job.url)
        finally:
            with self._lock:
                self._pending -= 1
                self._idle.notify_all()

    def cancel(self) -> None:
        self.cancel_event.set()
        self._emit({"type": "batch_status", "status": "Cancelling"})

    def _wait_for_batch(self) -> None:
        with self._lock:
            while self._pending:
                self._idle.wait(0.25)
            # Closing the door and declaring the batch over happen together,
            # so a submit either gets in first or is told to start a new one.
            self._active = False
            executor, self._executor = self._executor, None
        if executor:
            executor.shutdown(wait=True, cancel_futures=True)
        self._emit({"type": "batch_complete"})

    def _start_cooldown(self, seconds: float) -> None:
        """Hold the whole batch back for a while."""
        with self._cooldown_lock:
            self._cooldown_until = max(self._cooldown_until, time.monotonic() + seconds)

    def _hold_for_cooldown(self, job: DownloadJob) -> bool:
        """Wait out a cooldown another worker may have started.

        Returns False when the batch was cancelled while waiting.
        """
        waiting = False
        while not self.cancel_event.is_set():
            with self._cooldown_lock:
                remaining = self._cooldown_until - time.monotonic()
            if remaining <= 0:
                return True
            if not waiting:
                waiting = True
                self._status(job, "Waiting")
            self.cancel_event.wait(min(remaining, 0.5))
        return False

    def _download_one(self, job: DownloadJob, config: DownloadConfig) -> None:
        if self.cancel_event.is_set():
            self._status(job, "Cancelled")
            return

        self.logger.info("Starting: %s | %s", job.url, job.title or "untitled")
        rounds = max(0, config.rate_limit_retries)
        for round_index in range(rounds + 1):
            if not self._hold_for_cooldown(job):
                self._status(job, "Cancelled")
                return
            self._status(job, "Downloading")
            message = self._run_once(job, config)
            if message and not job.all_clients and fallback.handles(job.url):
                self.logger.info("Quick lookup failed for %s, trying the full one: %s", job.url, message)
                job.all_clients = True
                message = self._run_once(job, config)
            if message and not RATE_LIMITED.search(message) and youtube_music.rematch(job.url, job.page, self.logger):
                self.logger.info("The song matched to %s failed, trying a video of it: %s", job.url, message)
                message = self._run_once(job, config)
            if message is None:
                self._status(job, "Cancelled")
                return
            if not message:
                return                       # finished; _run_once set the status
            if round_index >= rounds or not RATE_LIMITED.search(message):
                if self.on_engine_failure is not None and not RATE_LIMITED.search(message):
                    try:
                        self.on_engine_failure(message)
                    except Exception:
                        self.logger.exception("Engine failure callback raised")
                backup = self._run_backup(job, config, message)
                if backup is None:
                    self._status(job, "Cancelled")
                    return
                if backup:
                    message = backup
                else:
                    return                   # the backup finished the job
                job.error = message
                self._status(job, "Failed", error=message)
                self.logger.error("Failed: %s | %s", job.url, message)
                return
            # Being refused is about the connection, so every worker waits.
            pause = RATE_LIMIT_BACKOFF[min(round_index, len(RATE_LIMIT_BACKOFF) - 1)]
            self._start_cooldown(pause)
            self.logger.warning("Throttled on %s; holding the batch %.0fs before trying again: %s",
                                job.url, pause, message)

    def _run_backup(self, job: DownloadJob, config: DownloadConfig, ytdlp_error: str) -> Optional[str]:
        """Try the job again with pytubefix after yt-dlp gave up on it.

        Same contract as _run_once: "" when the job finished, None when the
        batch was cancelled, or the error to report (yt-dlp's, with the
        backup's appended).
        """
        if job.clip or not fallback.available() or not fallback.handles(job.url) or self.cancel_event.is_set():
            return ytdlp_error
        self.logger.warning("yt-dlp failed on %s, trying %s: %s", job.url, fallback.NAME, ytdlp_error)
        self._status(job, "Downloading")
        state: dict[str, Any] = {}

        def on_title(title: str, thumbnail: str) -> None:
            if not job.title:
                job.title = title
            if not job.thumbnail and thumbnail:
                job.thumbnail = thumbnail
            self._emit({"type": "metadata", "job_id": job.job_id, "title": job.title,
                        "thumbnail": job.thumbnail})

        hook = self._progress_hook(job, state)

        def on_progress(done: int, total: Optional[int]) -> None:
            hook({"status": "downloading", "downloaded_bytes": done, "total_bytes": total})

        try:
            outcome, path = fallback.download(
                job.url, self._job_dir(job, config),
                audio_format=config.audio_format, audio_quality=config.audio_quality,
                quality=config.quality, video_codec=config.video_codec,
                skip_existing=config.skip_existing, ffmpeg=find_ffmpeg(config.ffmpeg_path),
                cancel=self.cancel_event, on_title=on_title, on_progress=on_progress,
                logger=self.logger,
            )
        except fallback.Cancelled:
            return None
        except Exception as exc:
            if self.cancel_event.is_set():
                return None
            self.logger.error("%s also failed on %s: %s", fallback.NAME, job.url, exc)
            return f"{ytdlp_error}  (backup downloader: {clean_error(exc) or exc.__class__.__name__})"
        job.output_path = str(path)
        if outcome != "skipped" and config.wants_h264:
            try:
                job.output_path = self._to_h264(job, config, job.output_path, None)
            except RuntimeError:        # cancelled
                return None
        if outcome == "skipped":
            self._status(job, "Skipped")
            self.logger.info("Skipped existing file: %s", job.url)
            return ""
        job.note = NOTE_BACKUP + (" (no subtitles)" if config.wants_subtitles else "")
        job.progress = 1.0
        self._status(job, "Completed")
        self.logger.info("Completed with %s: %s | %s", fallback.NAME, job.url, job.output_path)
        return ""

    def _run_once(self, job: DownloadJob, config: DownloadConfig) -> Optional[str]:
        """One go at the job, subtitle fallback included.

        Returns "" once it has finished and set its own status, None if the
        batch was cancelled, or the error to be judged by the caller.
        """
        # Captions are a nice-to-have: try with them, and when they are what
        # broke, fall back to a plain download instead of failing the video.
        attempts = [True, False] if config.wants_subtitles else [False]
        for index, with_subtitles in enumerate(attempts):
            retry_left = index + 1 < len(attempts)
            state: dict[str, Any] = {"media_done": False}
            try:
                outcome = self._attempt(job, config, with_subtitles, state)
            except Exception as exc:
                if self.cancel_event.is_set():
                    return None
                message = clean_error(exc) or exc.__class__.__name__
                # Either the message blames subtitles, or the video itself had
                # already arrived and only the caption step afterwards broke.
                if retry_left and (state["media_done"] or SUBTITLE_TROUBLE.search(message)):
                    job.note = NOTE_NO_SUBTITLES
                    self.logger.warning(
                        "Subtitles failed for %s, retrying without them: %s", job.url, message)
                    continue
                return message
            if self.cancel_event.is_set():
                return None
            if outcome == "skipped" and index == 0:
                self._status(job, "Skipped")
                self.logger.info("Skipped existing file: %s", job.url)
                return ""
            # A skip on the retry means the first pass had already written the
            # file before the caption step tripped, so it really did complete.
            self._status(job, "Completed")
            self.logger.info("Completed: %s | %s%s", job.url, job.output_path,
                             f" ({job.note})" if job.note else "")
            return ""
        return ""

    def _attempt(
        self,
        job: DownloadJob,
        config: DownloadConfig,
        with_subtitles: bool,
        state: dict[str, Any],
    ) -> str:
        """Run one download pass; returns completed, skipped or cancelled."""
        target_dir = self._job_dir(job, config)
        target_dir.mkdir(parents=True, exist_ok=True)
        options = self._options(job, config, target_dir, with_subtitles, state)
        url = job.page = youtube_music.watch_url(job.url, self.logger)
        _clip_cancel.event = self.cancel_event if job.clip else None
        with yt_dlp.YoutubeDL(options) as ydl:
            ydl.add_post_processor(self._tidy_title_step(), when="pre_process")
            if config.wants_h264:
                ydl.add_post_processor(self._h264_step(job, config))
            if config.audio_only:
                ydl.add_post_processor(self._spare_saved_step(config), when="before_dl")
            info = ydl.extract_info(url, download=False)
            head = self._first_entries(info)
            # A search target resolves to one hit, which is the video itself.
            item = head[0] if len(head) == 1 else info
            if item and item.get("title"):
                job.title = str(item["title"])
                if not job.thumbnail:
                    job.thumbnail = best_thumbnail(item)
                self._emit({"type": "metadata", "job_id": job.job_id, "title": job.title,
                            "thumbnail": job.thumbnail})
            if len(head) > 1:
                self._prepare_multi(job, ydl, config, info, head, target_dir)
            elif item and item.get("extractor_key") == "Generic":
                # The id of a bare file link is only its file name, and many are called master.m3u8.
                tag = hashlib.sha1(job.url.encode("utf-8")).hexdigest()[:8]
                ydl.params["outtmpl"]["default"] = str(target_dir / f"%(title).{title_room(target_dir)}s [{tag}]{self._clip_suffix(job)}.%(ext)s")
            if len(head) <= 1 and config.skip_existing and (saved := self._existing_output(ydl, item, config, target_dir)):
                job.output_path = str(saved)
                return "skipped"
            if self.cancel_event.is_set():
                return "cancelled"
            if with_subtitles:
                # ydl.params is the very dict we passed in, so editing it here
                # still reaches the download that follows.
                self._narrow_subtitle_langs(ydl.params, item)
            # What was just read is enough for a single video; reading its page again doubled the wait.
            single = item if len(head) == 1 or not (info or {}).get("entries") else None

            def fetch() -> None:
                if single and single.get("formats"):
                    ydl.process_ie_result(single, download=True)
                else:
                    ydl.download([url])

            try:
                fetch()
            except Exception as exc:
                if (not ydl.params.get("external_downloader") or self.cancel_event.is_set()
                        or not ARIA2_TROUBLE.search(str(exc))):
                    raise
                # A site that refuses many connections still gets the file over one.
                self.logger.warning("aria2 failed for %s, retrying without it: %s", job.url, clean_error(exc))
                ydl.params.pop("external_downloader", None)
                ydl.params["continuedl"] = False    # aria2's preallocated .part cannot be resumed
                fetch()
            if len(head) <= 1 and config.audio_only and item:
                self._embed_cover(config, ydl, item, target_dir)
        return "completed"

    @staticmethod
    def _tidy_title_step() -> Any:
        """Leaves "(Official Video)" and the like out of the title, and so out of the file's name."""
        class TidyTitle(yt_dlp.postprocessor.PostProcessor):
            def run(self, info: dict[str, Any]) -> tuple[list[str], dict[str, Any]]:
                if info.get("title"):
                    info.setdefault("uploaded_title", info["title"])
                    info["title"] = song_info.tidy_title(info["title"])
                return [], info

        return TidyTitle()

    @staticmethod
    def _spare_saved_step(config: DownloadConfig) -> Any:
        """Keeps a video that is already saved when its sound is wanted too.

        yt-dlp makes the song from that file instead of downloading it again, then deletes it.
        """
        class SpareSaved(yt_dlp.postprocessor.PostProcessor):
            def run(self, info: dict[str, Any]) -> tuple[list[str], dict[str, Any]]:
                source = Path(self._downloader.prepare_filename(info))
                self._downloader.params["keepvideo"] = source.is_file() and source.suffix != f".{config.target_ext}"
                return [], info

        return SpareSaved()

    def _h264_step(self, job: DownloadJob, config: DownloadConfig) -> Any:
        """The last yt-dlp step for each file, so every clip of a post is covered."""
        manager = self

        class ToH264(yt_dlp.postprocessor.PostProcessor):
            def run(self, info: dict[str, Any]) -> tuple[list[str], dict[str, Any]]:
                info["filepath"] = manager._to_h264(job, config, info["filepath"], info.get("duration"))
                return [], info

        return ToH264()

    def _to_h264(self, job: DownloadJob, config: DownloadConfig, path: str, duration: Any) -> str:
        """Convert a video the site only had in another codec. Returns where it is now.

        Any failure keeps the video as it came, which beats having none.
        """
        ffmpeg = find_ffmpeg(config.ffmpeg_path)
        source = Path(path)
        if not ffmpeg or source.suffix.lower() not in VIDEO_EXTS:
            return path
        codec = transcode.video_codec(ffmpeg, path)
        if codec in ("", "h264"):
            return path
        self.logger.info("Converting %s to H.264: %s", codec, source)

        def on_progress(part: float) -> None:
            job.progress = part
            self._emit({"type": "progress", "job_id": job.job_id, "downloaded": job.downloaded_bytes,
                        "total": job.total_bytes, "speed": None, "eta": None, "progress": part})

        job.converting = True
        try:
            on_progress(0.0)
            return str(transcode.convert(ffmpeg, source, float(duration or 0), on_progress, self.cancel_event.is_set))
        except transcode.Cancelled:
            # Left behind, it would count as already downloaded next time.
            source.unlink(missing_ok=True)
            raise RuntimeError("Download cancelled by user") from None
        except (OSError, RuntimeError) as exc:
            self.logger.error("Could not convert %s to H.264: %s", source, exc)
            return path
        finally:
            job.converting = False

    def _embed_cover(self, config: DownloadConfig, ydl: Any, item: dict[str, Any], target_dir: Path) -> None:
        """Put the album cover (else the video still, squared) into a downloaded song.

        Any failure leaves the song as it is: a missing cover must not cost the download.
        """
        ffmpeg = find_ffmpeg(config.ffmpeg_path)
        song = self._prepared_path(ydl, item, target_dir, config.target_ext)
        if not ffmpeg or config.audio_format not in COVER_FORMATS or not song.is_file():
            return
        artist = item.get("artist") or item.get("creator") or item.get("uploader") or ""
        url = (song_info.cover(artist, item.get("track") or item.get("title") or "", item.get("duration"))
               or item.get("thumbnail") or "")
        if not url:
            return
        cover = song.with_name(f"{song.stem}.cover.jpg")
        out = song.with_name(f"{song.stem}.cover-out{song.suffix}")
        try:
            with urlopen(Request(url, headers={"User-Agent": song_info.USER_AGENT}), timeout=30) as response:
                cover.write_bytes(response.read())
            subprocess.run(
                [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(song), "-i", str(cover),
                 "-map", "0:a", "-map", "1:v", "-c:a", "copy", "-c:v", "mjpeg",
                 "-vf", "crop='min(iw,ih)':'min(iw,ih)'", "-disposition:v", "attached_pic",
                 *(["-id3v2_version", "3"] if song.suffix == ".mp3" else []), str(out)],
                check=True, capture_output=True, timeout=120, creationflags=NO_WINDOW)
            os.replace(out, song)
        except Exception as exc:
            self.logger.warning("Could not add a cover to %s: %s", song.name, exc)
        finally:
            cover.unlink(missing_ok=True)
            out.unlink(missing_ok=True)

    @staticmethod
    def _first_entries(info: Optional[dict[str, Any]], count: int = 2) -> list[dict[str, Any]]:
        """Peek at the head of a playlist result without extracting all of it.

        yt-dlp hands back a lazy list for a long playlist, so taking its length
        would extract every entry. Two are enough to tell a single item from
        several, and several photos of one post from separate videos.
        """
        if not info or info.get("_type") != "playlist":
            return []
        entries = info.get("entries") or ()
        return [entry for entry in itertools.islice(iter(entries), count) if isinstance(entry, dict)]

    @staticmethod
    def _one_post(entries: list[dict[str, Any]]) -> bool:
        """True when the items belong to one post rather than being separate videos.

        An Instagram carousel reports every photo and clip under the post's own
        URL and title; a playlist's entries each have a page of their own.
        """
        urls = {_entry_url(entry) for entry in entries}
        urls.discard("")
        return len(urls) <= 1

    def _prepare_multi(
        self,
        job: DownloadJob,
        ydl: Any,
        config: DownloadConfig,
        info: dict[str, Any],
        head: list[dict[str, Any]],
        target_dir: Path,
    ) -> None:
        """Set a link that holds several media up to write one file per item."""
        if not self._one_post(head):
            # A playlist that was never expanded into its own rows; leave the
            # naming alone and let each video keep its title.
            return
        entries = info.get("entries")
        job.media_count = len(entries) if isinstance(entries, (list, tuple)) else len(head)
        self._emit({"type": "media_count", "job_id": job.job_id, "count": job.media_count})
        self.logger.info("%s holds %d media items", job.url, job.media_count)
        # Every item carries the post's own title, so the plain template would
        # have them all write over one another.
        template = str(target_dir / f"%(title).{min(100, title_room(target_dir))}B - %(playlist_index)s [%(id)s].%(ext)s")
        # yt-dlp normalises a string outtmpl into this dict in its constructor;
        # read what is actually there rather than assuming the dict is present.
        outtmpl = ydl.params.get("outtmpl")
        if isinstance(outtmpl, dict):
            outtmpl["default"] = template
        else:
            ydl.params["outtmpl"] = {"default": template}
        if config.skip_existing:
            # yt-dlp then leaves items that are already on disk alone.
            ydl.params["overwrites"] = None

    @staticmethod
    def _clip_suffix(job: DownloadJob) -> str:
        return f" ({clip_label(job.clip)})".replace(":", ".").replace("–", "-") if job.clip else ""

    @staticmethod
    def _job_dir(job: DownloadJob, config: DownloadConfig) -> Path:
        if config.playlist_folders and job.playlist_title:
            return config.output_dir / safe_folder_name(job.playlist_title)
        return config.output_dir

    @staticmethod
    def _narrow_subtitle_langs(options: dict[str, Any], info: Optional[dict[str, Any]]) -> None:
        """Ask only for the caption languages this video actually offers.

        yt-dlp merely warns about a language it cannot find, but narrowing the
        request keeps the convert and embed steps from running on nothing and
        removes the most common reason a caption download errors out.
        """
        if not info:
            return
        wanted = [str(lang) for lang in (options.get("subtitleslangs") or [])]
        if any(lang.lower() in {"all", "-all"} for lang in wanted):
            return
        available: set[str] = set(info.get("subtitles") or {})
        if options.get("writeautomaticsub"):
            available |= set(info.get("automatic_captions") or {})
        # "en" should also match the "en-US" / "en-orig" style codes.
        keep = [lang for lang in wanted
                if any(code == lang or code.startswith(f"{lang}-") for code in available)]
        if keep:
            options["subtitleslangs"] = keep
        else:
            options["writesubtitles"] = False
            options["writeautomaticsub"] = False

    def _options(
        self,
        job: DownloadJob,
        config: DownloadConfig,
        target_dir: Path,
        with_subtitles: bool,
        state: Optional[dict[str, Any]] = None,
    ) -> dict[str, Any]:
        options: dict[str, Any] = {
            # The id keeps two videos with one title apart.
            "outtmpl": str(target_dir / f"%(title).{title_room(target_dir)}s [%(id)s]{self._clip_suffix(job)}.%(ext)s"),
            "windowsfilenames": True,
            "restrictfilenames": False,
            "noplaylist": True,
            "continuedl": True,
            "retries": 5,
            "fragment_retries": 5,
            "progress_hooks": [self._progress_hook(job, state)],
            "postprocessor_hooks": [self._postprocessor_hook(job)],
            "quiet": True,
            "no_warnings": True,
            "color": "no_color",
            "logger": self.logger,
        }
        if not config.playlists:
            # One link, one file. This also keeps the probe below from walking
            # a whole playlist just to find out how long it is.
            options["playlistend"] = 1
        if fallback.handles(job.url) and not job.all_clients and not with_subtitles:
            # One client lists the same formats as yt-dlp's whole set, in half the time.
            # A yt-dlp that no longer knows it goes back to its own choice.
            options["extractor_args"] = {"youtube": {"player_client": ["visionos"]}}
        if config.request_pause > 0 and self._pending > 1:
            # Spacing the extraction requests is what keeps a long batch from
            # being throttled: each job asks for a search page, a watch page
            # and a player response, and it is the watch page coming back
            # incomplete that costs us playable media URLs.
            options["sleep_interval_requests"] = config.request_pause
        # Point yt-dlp at whatever we resolved rather than letting it search PATH
        # on its own: an auto-downloaded FFmpeg lives beside the app, not on PATH.
        # The directory is passed so ffprobe is picked up alongside ffmpeg.
        resolved = find_ffmpeg(config.ffmpeg_path)
        if resolved:
            options["ffmpeg_location"] = str(Path(resolved).parent)
        elif config.ffmpeg_path:
            options["ffmpeg_location"] = config.ffmpeg_path
        if job.clip:
            start, end = job.clip
            options["download_ranges"] = lambda _info, _ydl: [{"start_time": start, "end_time": end}]
            options["force_keyframes_at_cuts"] = True       # cut at the second asked for, not the nearest keyframe
        # A clip is cut by FFmpeg while it downloads, which aria2 cannot do.
        aria2 = aria2_setup.find_aria2c() if ARIA2_WATCHED and not job.clip else None
        if aria2:
            # yt-dlp asks aria2 for 16 connections per file; without it, its own one.
            options["external_downloader"] = {"default": aria2}

        postprocessors: list[dict[str, Any]] = []
        if config.audio_only:
            # A stream already in the wanted codec needs no slow conversion.
            options["format"] = {"m4a": "ba[ext=m4a]/ba/b", "opus": "ba[acodec=opus]/ba/b"}.get(
                config.audio_format, "ba/b")
            extract: dict[str, Any] = {
                "key": "FFmpegExtractAudio",
                "preferredcodec": config.audio_format,
            }
            if config.audio_format not in LOSSLESS_AUDIO:
                extract["preferredquality"] = config.audio_quality
            postprocessors.append(extract)
        else:
            options["format"] = self._format_for(config.quality, config.video_codec)
            options["merge_output_format"] = "mp4"
        if with_subtitles and config.wants_subtitles:
            postprocessors.extend(self._subtitle_options(options, config, bool(resolved)))
        if postprocessors:
            options["postprocessors"] = postprocessors
        return options

    @staticmethod
    def _subtitle_options(
        options: dict[str, Any], config: DownloadConfig, has_ffmpeg: bool
    ) -> list[dict[str, Any]]:
        """Turn on subtitle downloads and return the postprocessors they need."""
        options["writesubtitles"] = True
        options["writeautomaticsub"] = config.subtitle_auto
        options["subtitleslangs"] = subtitle_languages(config.subtitle_langs)
        options["subtitlesformat"] = "srt/vtt/best"

        postprocessors: list[dict[str, Any]] = []
        keep_files = config.subtitle_mode in KEEP_SUBTITLE_MODES
        if keep_files and has_ffmpeg:
            # Sources often only offer VTT; .srt is what players expect.
            postprocessors.append({"key": "FFmpegSubtitlesConvertor", "format": "srt"})
        if config.subtitle_mode in EMBED_SUBTITLE_MODES:
            postprocessors.append({"key": "FFmpegEmbedSubtitle", "already_have_subtitle": keep_files})
        return postprocessors

    def _postprocessor_hook(self, job: DownloadJob) -> Callable[[dict[str, Any]], None]:
        def hook(data: dict[str, Any]) -> None:
            # Postprocessing renames the file (merge, audio extraction), so the path
            # recorded by the progress hook is stale by the time the job finishes.
            if data.get("status") != "finished":
                return
            path = (data.get("info_dict") or {}).get("filepath")
            if path:
                job.output_path = str(path)
        return hook

    @staticmethod
    def _format_for(quality: str, codec: str = DEFAULT_VIDEO_CODEC) -> str:
        """The yt-dlp format for the Quality and Video codec settings.

        The best stream in that codec within the quality cap comes first, and
        anything else is the fallback, so a site that does not offer it still
        downloads; for H.264, _to_h264 then converts it. With H.264, YouTube
        tops out at 1080p even when the cap is higher; "any" takes the best.
        """
        cap = "" if quality == "Best available" else f"[height<={int(quality.rstrip('p'))}]"
        fallback = f"bv*{cap}+ba/b{cap}/b"
        wanted = VIDEO_CODEC_FILTERS.get(codec, VIDEO_CODEC_FILTERS[DEFAULT_VIDEO_CODEC])
        if not wanted:
            return fallback
        # H.264 sits best beside AAC, the soundtrack every MP4 player expects.
        with_aac = f"bv*{cap}{wanted}+ba[ext=m4a]/" if codec == "h264" else ""
        # Instagram names no codec for its ready-made MP4s, which are H.264, only for its VP9 streams.
        unnamed = f"b{cap}{wanted}[ext=mp4]/".replace("<=", "<=?").replace("~=", "~=?") if codec == "h264" else ""
        return f"{with_aac}bv*{cap}{wanted}+ba/b{cap}{wanted}/{unnamed}{fallback}"

    def _progress_hook(
        self, job: DownloadJob, state: Optional[dict[str, Any]] = None
    ) -> Callable[[dict[str, Any]], None]:
        def hook(data: dict[str, Any]) -> None:
            # Raising from a progress hook is yt-dlp's supported way to stop
            # an in-flight download without killing its worker thread.
            if self.cancel_event.is_set():
                raise RuntimeError("Download cancelled by user")
            status = data.get("status")
            if status == "downloading":
                downloaded = int(data.get("downloaded_bytes") or 0)
                total = data.get("total_bytes") or data.get("total_bytes_estimate")
                job.downloaded_bytes = downloaded
                job.total_bytes = int(total) if total else None
                job.speed = float(data["speed"]) if data.get("speed") else None
                job.eta = int(data["eta"]) if data.get("eta") is not None else None
                job.progress = downloaded / job.total_bytes if job.total_bytes else 0.0
                # yt-dlp calls this for every chunk. A row can only show so
                # much, so several downloads at once do not need to push
                # thousands of events a second at the window.
                now = time.monotonic()
                if state is not None and now - state.get("last_emit", 0.0) < PROGRESS_INTERVAL:
                    return
                if state is not None:
                    state["last_emit"] = now
                self._emit({"type": "progress", "job_id": job.job_id, "downloaded": downloaded,
                            "total": job.total_bytes, "speed": job.speed, "eta": job.eta,
                            "progress": job.progress})
            elif status == "finished":
                # The media itself is on disk now; anything that fails after this
                # point is postprocessing, which must not lose the download.
                if state is not None:
                    state["media_done"] = True
                job.output_path = str(data.get("filename") or "")
                self._emit({"type": "progress", "job_id": job.job_id, "downloaded": job.downloaded_bytes,
                            "total": job.total_bytes, "speed": None, "eta": 0, "progress": 1.0})
        return hook

    @staticmethod
    def _prepared_path(ydl: Any, info: dict[str, Any], output_dir: Path, ext: str = "", template: Optional[str] = None) -> Path:
        path = Path(ydl.prepare_filename(info, outtmpl=template))
        if path.parent != output_dir:
            path = output_dir / path.name
        return path.with_suffix(f".{ext}") if ext else path

    def _existing_output(
        self, ydl: Any, info: dict[str, Any], config: DownloadConfig, target_dir: Path
    ) -> Optional[Path]:
        """The file this was saved to before, if it is still there."""
        if not info:
            return None
        # Files saved before titles were tidied and shortened keep their longer name.
        whole = re.sub(r"%\(title\)\.\d+s", "%(title)s", ydl.params["outtmpl"]["default"])
        for title, template in ((info.get("title"), None), (info.get("uploaded_title") or info.get("title"), whole)):
            prepared = self._prepared_path(ydl, {**info, "title": title}, target_dir, template=template)
            candidates = [prepared.with_suffix(f".{config.target_ext}")]
            if not config.audio_only:       # a saved video is not the song asked for
                candidates.append(prepared)
            for path in candidates:
                if path.is_file() and path.stat().st_size > 0:
                    return path
        return None

    def _status(self, job: DownloadJob, status: str, error: str = "") -> None:
        job.status = status
        if error:
            job.error = error
        self._emit({"type": "status", "job_id": job.job_id, "status": status,
                    "error": job.error, "note": job.note, "output_path": job.output_path,
                    "media_count": job.media_count})

    def _emit(self, event: dict[str, Any]) -> None:
        self.event_queue.put(event)


def find_ffmpeg(configured_path: str = "") -> Optional[str]:
    """Return a usable ffmpeg executable or None."""
    if configured_path:
        candidate = Path(configured_path)
        if candidate.is_file():
            return str(candidate)
        if candidate.is_dir():
            for name in ("ffmpeg.exe", "ffmpeg"):
                path = candidate / name
                if path.is_file():
                    return str(path)
    try:
        from ffmpeg_setup import installed_ffmpeg
        downloaded = installed_ffmpeg()
    except Exception:
        downloaded = None
    if downloaded:
        return str(downloaded)
    for folder in os.environ.get("PATH", "").split(os.pathsep):
        candidate = Path(folder) / ("ffmpeg.exe" if os.name == "nt" else "ffmpeg")
        if candidate.is_file():
            return str(candidate)
    return None


def drop_unresolvable_path_entries() -> list[str]:
    """Remove PATH folders that Windows refuses to resolve, and return them.

    yt-dlp calls os.path.realpath on every PATH entry while looking for a
    JavaScript runtime, and realpath raises on a junction Windows marks as an
    untrusted mount point (WinError 448), e.g. Scoop's per-user "current"
    links. That one bad entry fails every download, so drop it up front: the
    app never needs anything from such a folder.
    """
    entries = os.environ.get("PATH", "").split(os.pathsep)
    kept: list[str] = []
    dropped: list[str] = []
    for entry in entries:
        if entry:
            try:
                os.path.realpath(entry)
            except (OSError, ValueError):
                dropped.append(entry)
                continue
        kept.append(entry)
    if dropped:
        os.environ["PATH"] = os.pathsep.join(kept)
    return dropped
