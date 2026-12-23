"""What the player can open, and one entry of its queue.

Plain Python on purpose: the main window checks files against this on every
card it draws, and must not load QtMultimedia just to do that.
"""

from __future__ import annotations

import re
import time
from dataclasses import dataclass
from pathlib import Path

VIDEO_EXTS = {".mp4", ".mkv", ".webm", ".mov", ".m4v", ".avi", ".flv", ".ts", ".3gp", ".wmv", ".mpg", ".mpeg"}
AUDIO_EXTS = {".mp3", ".m4a", ".aac", ".opus", ".ogg", ".oga", ".flac", ".wav", ".wma", ".alac", ".aiff", ".weba"}
MEDIA_FILTER = "Media files (" + " ".join(f"*{ext}" for ext in sorted(VIDEO_EXTS | AUDIO_EXTS)) + ");;All files (*)"

# Stream links from most sites last a few hours; resolve again well before that.
STREAM_TTL = 2 * 60 * 60


# The site's id, which downloads carry at the end of their name: "Song [dQw4w9WgXcQ].mp3".
_FILE_ID = re.compile(r" \[[\w-]{6,}\]$")


def file_title(path: str) -> str:
    """What to call a file that has no title of its own."""
    return _FILE_ID.sub("", Path(path).stem)


def title_room(folder: Path) -> int:
    """How many letters of a title fit in a file's name there: Windows allows 259 for a whole path."""
    # 60 are for the id, a clip's times and endings such as ".f137.mp4.part.aria2".
    return max(40, min(150, 259 - 60 - len(str(folder.absolute()))))


def is_playable(path: str) -> bool:
    suffix = Path(path).suffix.lower() if path else ""
    return suffix in VIDEO_EXTS or suffix in AUDIO_EXTS


def is_audio_path(path: str) -> bool:
    return bool(path) and Path(path).suffix.lower() in AUDIO_EXTS


@dataclass
class PlayItem:
    """One entry in the play queue: a file on disk, or a page to stream."""

    title: str
    path: str = ""              # a local file; empty for a stream
    page_url: str = ""          # what yt-dlp resolves when there is no file
    thumbnail: str = ""
    audio_only: bool = False    # stream just the soundtrack
    subtitle: str = ""
    artist: str = ""           # who made the song, for the cover and lyrics lookups
    track: str = ""            # the song's own name, when the site gives one apart from the title
    duration: float = 0.0      # seconds, once a stream is resolved
    # Filled in when a stream is resolved.
    video_url: str = ""
    audio_url: str = ""
    resolved_at: float = 0.0
    has_video: bool = True
    webpage: str = ""          # the page yt-dlp found, e.g. the video behind a search
    codec: str = ""            # set when the picture is in a codec the player cannot decode
    live: bool = False         # a TV channel: page_url is the stream itself, and it never ends

    @property
    def is_stream(self) -> bool:
        return not self.path

    @property
    def key(self) -> str:
        return str(Path(self.path).resolve()).lower() if self.path else self.page_url

    @property
    def is_audio(self) -> bool:
        if self.path:
            return is_audio_path(self.path)
        return self.audio_only or not self.has_video

    @property
    def resolved(self) -> bool:
        return bool(self.video_url) and time.time() - self.resolved_at < STREAM_TTL

    def forget_stream(self) -> None:
        self.video_url = self.audio_url = ""
        self.resolved_at = 0.0
