"""A second, independent way to download from YouTube: pytubefix.

yt-dlp is the main engine and handles hundreds of sites. When it fails on a
YouTube link (usually because YouTube changed something and yt-dlp has not
caught up yet), the same job is tried again here. pytubefix is maintained
separately and breaks at different times, so one engine being down rarely
means both are.

The backup is deliberately plain: the best video and audio streams within the
quality cap, joined by FFmpeg without re-encoding; or the best audio stream,
converted to the chosen format. Subtitles and multi-item posts stay yt-dlp's.

pytubefix ships its own 90 MB Node.js, which the app does not bundle. The
clients tried first (VISION_OS, ANDROID_VR) do not need Node at all; the WEB
client, tried last, uses a Node already installed on the PC if there is one.
"""

from __future__ import annotations

import logging
import os
import re
import shutil
import subprocess
import threading
from pathlib import Path
from typing import Any, Callable, Optional
from urllib.parse import parse_qs, urlparse

import youtube_music
from media_files import title_room
from song_info import tidy_title

PYTUBEFIX_IMPORT_ERROR = ""
try:
    import pytubefix
    from pytubefix import Playlist, Search, YouTube
except Exception as _exc:
    pytubefix = None  # type: ignore[assignment]
    PYTUBEFIX_IMPORT_ERROR = f"{_exc.__class__.__name__}: {_exc}"

# Tried in order. The first two answer without Node; WEB needs it.
CLIENTS = ("VISION_OS", "ANDROID_VR", "WEB")
NAME = "pytubefix"
YOUTUBE_HOSTS = {"youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be",
                 "www.youtube-nocookie.com", "youtube-nocookie.com"}
SEARCH_PREFIX = re.compile(r"^yt(?:search|msearch)\d*:", re.IGNORECASE)
CODEC_PREFIX = {"h264": ("avc1", "avc"), "vp9": ("vp9", "vp09"), "av1": ("av01",), "any": ()}
NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)

ProgressFn = Callable[[int, Optional[int]], None]


class Cancelled(Exception):
    pass


def available() -> bool:
    return pytubefix is not None


def _use_system_node() -> None:
    """Point pytubefix at the PC's own Node, since its bundled one is left out."""
    node = shutil.which("node")
    if not node or pytubefix is None:
        return
    try:
        from pytubefix.sig_nsig import node_runner
        from pytubefix.botGuard import bot_guard
    except Exception:
        return
    bundled = node_runner.NodeRunner._node_path()
    if not Path(bundled).is_file():
        node_runner.NodeRunner._node_path = staticmethod(lambda: node)  # type: ignore[method-assign]
        bot_guard.NODE_PATH = node


_use_system_node()


def handles(url: str) -> bool:
    """True for a YouTube video link or a YouTube search target."""
    if SEARCH_PREFIX.match(url.strip()):
        return True
    try:
        parsed = urlparse(url.strip())
    except ValueError:
        return False
    host = (parsed.hostname or "").lower()
    if host not in YOUTUBE_HOSTS:
        return False
    if host == "youtu.be":
        return bool(parsed.path.strip("/"))
    return parsed.path.startswith(("/watch", "/shorts/", "/live/", "/embed/", "/v/"))


def is_youtube_playlist(url: str) -> bool:
    try:
        parsed = urlparse(url.strip())
    except ValueError:
        return False
    return (parsed.hostname or "").lower() in YOUTUBE_HOSTS and bool(parse_qs(parsed.query).get("list"))


def _resolve(url: str) -> str:
    """Turn ytsearch1:<words> into the song's page, or the top hit's."""
    url = youtube_music.watch_url(url)
    match = SEARCH_PREFIX.match(url.strip())
    if not match:
        return url
    query = url.strip()[match.end():]
    videos = Search(query).videos
    if not videos:
        raise RuntimeError(f"No YouTube results for “{query}”.")
    return videos[0].watch_url


def safe_filename(title: str) -> str:
    """Name a file the way yt-dlp would, so "skip existing" sees the same file."""
    try:
        from yt_dlp.utils import sanitize_filename
        name = sanitize_filename(title)
    except Exception:
        name = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", title)
    name = name.strip().rstrip(".")
    return name[:180] or "video"


def expand_playlist(url: str, limit: int = 0) -> tuple[str, list[tuple[str, str]]]:
    """(playlist title, [(video url, title)]) for a YouTube playlist link."""
    if pytubefix is None:
        raise RuntimeError(f"pytubefix is not available ({PYTUBEFIX_IMPORT_ERROR}).")
    playlist = Playlist(url)
    entries: list[tuple[str, str]] = []
    for video in playlist.videos:
        entries.append((video.watch_url, video.title or ""))
        if limit > 0 and len(entries) >= limit:
            break
    return str(playlist.title or "Playlist"), entries


# -------------------------------------------------------------------- download
def _codec(stream: Any) -> str:
    return str(getattr(stream, "video_codec", "") or getattr(stream, "audio_codec", "") or "").lower()


def _height(stream: Any) -> int:
    res = str(getattr(stream, "resolution", "") or "")
    return int(res[:-1]) if res.endswith("p") and res[:-1].isdigit() else 0


def _pick_video(streams: Any, cap: int, codec: str) -> Optional[Any]:
    wanted = CODEC_PREFIX.get(codec, CODEC_PREFIX["h264"])
    videos = [s for s in streams.filter(only_video=True) if _height(s) and (not cap or _height(s) <= cap)]
    if not videos:
        return None

    def rank(s: Any) -> tuple:
        preferred = bool(wanted) and _codec(s).startswith(wanted)
        return (preferred, _height(s), int(getattr(s, "fps", 0) or 0), int(getattr(s, "bitrate", 0) or 0))

    return max(videos, key=rank)


def _pick_audio(streams: Any, prefer_m4a: bool) -> Optional[Any]:
    audios = list(streams.filter(only_audio=True))
    if not audios:
        return None

    def rank(s: Any) -> tuple:
        m4a = str(getattr(s, "mime_type", "")).endswith("mp4")
        # Skip dubbed/descriptive tracks when the original is there.
        original = not getattr(s, "is_dubbed", False)
        abr = str(getattr(s, "abr", "") or "")
        kbps = int(abr[:-4]) if abr.endswith("kbps") and abr[:-4].isdigit() else 0
        return (original, m4a or not prefer_m4a, kbps)

    return max(audios, key=rank)


def _ffmpeg(ffmpeg: str, args: list[str], cancel: threading.Event) -> None:
    proc = subprocess.Popen([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *args],
                            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                            creationflags=NO_WINDOW)
    while True:
        try:
            _, err = proc.communicate(timeout=0.5)
            break
        except subprocess.TimeoutExpired:
            if cancel.is_set():
                proc.kill()
                proc.communicate()
                raise Cancelled()
    if proc.returncode != 0:
        tail = (err or b"").decode("utf-8", "replace").strip().splitlines()[-3:]
        raise RuntimeError("FFmpeg failed: " + (" ".join(tail) or f"exit code {proc.returncode}"))


AUDIO_ARGS = {
    "mp3": lambda q: ["-c:a", "libmp3lame", "-b:a", f"{q}k"],
    "m4a": lambda q: ["-c:a", "aac", "-b:a", f"{q}k"],
    "opus": lambda q: ["-c:a", "libopus", "-b:a", f"{q}k"],
    "wav": lambda q: ["-c:a", "pcm_s16le"],
    "flac": lambda q: ["-c:a", "flac"],
}


def download(
    url: str,
    target_dir: Path,
    *,
    audio_format: str = "",
    audio_quality: str = "192",
    quality: str = "Best available",
    video_codec: str = "h264",
    skip_existing: bool = True,
    ffmpeg: Optional[str] = None,
    cancel: threading.Event,
    on_title: Callable[[str, str], None] = lambda title, thumb: None,
    on_progress: ProgressFn = lambda done, total: None,
    logger: Optional[logging.Logger] = None,
) -> tuple[str, Path]:
    """Download one YouTube video. Returns ("completed" | "skipped", path).

    Raises Cancelled when `cancel` is set, or RuntimeError on failure.
    """
    if pytubefix is None:
        raise RuntimeError(f"pytubefix is not available ({PYTUBEFIX_IMPORT_ERROR}).")
    log = logger or logging.getLogger(__name__)
    url = _resolve(url)

    done = {"before": 0, "current": 0, "total": None}

    def progress(stream: Any, _chunk: bytes, remaining: int) -> None:
        size = int(getattr(stream, "filesize", 0) or 0)
        done["current"] = max(0, size - remaining)
        on_progress(done["before"] + done["current"], done["total"])

    errors: list[str] = []
    yt = streams = None
    for client in CLIENTS:
        if cancel.is_set():
            raise Cancelled()
        try:
            yt = YouTube(url, client=client, on_progress_callback=progress)
            streams = yt.streams
            if not len(streams):
                raise RuntimeError("no streams offered")
            break
        except Exception as exc:
            errors.append(f"{client}: {exc}")
            log.info("pytubefix client %s failed on %s: %s", client, url, exc)
            yt = streams = None
    if yt is None or streams is None:
        raise RuntimeError("; ".join(errors) or "pytubefix could not read the video")

    title = str(yt.title or yt.video_id)
    on_title(title, str(getattr(yt, "thumbnail_url", "") or ""))
    name = f"{safe_filename(tidy_title(title))[:title_room(target_dir)]} [{yt.video_id}]"
    # Files saved before titles were tidied and shortened keep their longer name.
    names = (name, f"{safe_filename(title)} [{yt.video_id}]")
    target_dir.mkdir(parents=True, exist_ok=True)
    stop = cancel.is_set

    if audio_format:
        final = target_dir / f"{name}.{audio_format}"
        if skip_existing and (saved := _saved(target_dir, names, audio_format)):
            return "skipped", saved
        if not ffmpeg:
            raise RuntimeError(f"Converting to {audio_format.upper()} needs FFmpeg.")
        audio = _pick_audio(streams, prefer_m4a=audio_format in {"m4a", "mp3"})
        if audio is None:
            raise RuntimeError("YouTube offered no audio stream.")
        done["total"] = int(audio.filesize or 0) or None
        part = audio.download(output_path=str(target_dir), filename=f"{name}.backup-audio.{audio.subtype}",
                              skip_existing=False, interrupt_checker=stop, max_retries=2)
        if cancel.is_set() or not part:
            _remove(part)
            raise Cancelled()
        try:
            copy_ok = (audio_format == "m4a" and _codec(audio).startswith("mp4a")) or \
                      (audio_format == "opus" and _codec(audio) == "opus")
            codec_args = ["-c:a", "copy"] if copy_ok else AUDIO_ARGS[audio_format](audio_quality)
            _ffmpeg(ffmpeg, ["-i", part, "-vn", *codec_args, str(final)], cancel)
        except BaseException:
            _remove(str(final))     # a half-written song would count as already downloaded
            raise
        finally:
            _remove(part)
        return "completed", final

    final = target_dir / f"{name}.mp4"
    if skip_existing and (saved := _saved(target_dir, names, "mp4")):
        return "skipped", saved
    cap = 0 if quality == "Best available" else int(quality.rstrip("p"))
    video = _pick_video(streams, cap, video_codec) if ffmpeg else None
    audio = _pick_audio(streams, prefer_m4a=True) if video is not None else None
    if video is None or audio is None:
        # No FFmpeg to join separate streams: take the best single file.
        single = streams.filter(progressive=True, file_extension="mp4").order_by("resolution").last()
        if single is None:
            raise RuntimeError("YouTube offered no stream this app can save without FFmpeg.")
        done["total"] = int(single.filesize or 0) or None
        path = single.download(output_path=str(target_dir), filename=final.name, skip_existing=False,
                               interrupt_checker=stop, max_retries=2)
        if cancel.is_set() or not path:
            _remove(path)
            raise Cancelled()
        return "completed", Path(path)

    done["total"] = (int(video.filesize or 0) + int(audio.filesize or 0)) or None
    parts: list[Optional[str]] = []
    joining = False
    try:
        parts.append(video.download(output_path=str(target_dir), filename=f"{name}.backup-video.{video.subtype}",
                                    skip_existing=False, interrupt_checker=stop, max_retries=2))
        if cancel.is_set() or not parts[-1]:
            raise Cancelled()
        done["before"], done["current"] = int(video.filesize or 0), 0
        parts.append(audio.download(output_path=str(target_dir), filename=f"{name}.backup-audio.{audio.subtype}",
                                    skip_existing=False, interrupt_checker=stop, max_retries=2))
        if cancel.is_set() or not parts[-1]:
            raise Cancelled()
        joining = True
        _ffmpeg(ffmpeg, ["-i", str(parts[0]), "-i", str(parts[1]), "-map", "0:v:0", "-map", "1:a:0",
                         "-c", "copy", "-movflags", "+faststart", str(final)], cancel)
    except BaseException:
        if joining:   # a half-written join is not a video
            _remove(str(final))
        raise
    finally:
        for part in parts:
            _remove(part)
    return "completed", final


def _saved(folder: Path, names: tuple[str, ...], ext: str) -> Optional[Path]:
    paths = (folder / f"{name}.{ext}" for name in names)
    return next((path for path in paths if path.is_file() and path.stat().st_size > 0), None)


def _remove(path: Optional[str]) -> None:
    if path:
        try:
            os.remove(path)
        except OSError:
            pass
