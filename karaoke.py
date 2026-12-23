"""A copy of a song with its sound changed: karaoke, another key, the equalizer.

For karaoke the singing is turned down.

Singers are nearly always mixed equally into the left and right channels, so
subtracting one from the other removes them. That also takes the bass and the
kick drum, which sit in the middle too; those are put back from below the voice,
and the cymbals from above it.
"""

from __future__ import annotations

import logging
import re
import subprocess
from pathlib import Path

from PySide6.QtCore import QThread, Signal

from sound_panel import sound_filter
from transcode import NO_WINDOW

# What a version is made of: the item's key, percent of the singer kept (None without karaoke),
# semitones, and the equalizer's gains.
SoundWant = tuple[str, "int | None", int, tuple[int, ...]]
LONGEST_MS = 60 * 60 * 1000     # an hour's version is about 350 MB, and a live stream would never end

# {voice} is how much of the original to leave in, as a guide to sing to; {music} is the rest.
FILTER = (
    "[0:a:0]aformat=channel_layouts=stereo,asplit=4[a][b][c][d];"
    "[a]pan=mono|c0=0.8*c0-0.8*c1,volumedetect[sides];"
    "[b]pan=mono|c0=0.5*c0+0.5*c1,lowpass=f=150[bass];"
    "[c]pan=mono|c0=0.5*c0+0.5*c1,highpass=f=8000[air];"
    # The same sound on both sides: opposite ones would cancel out on a single speaker.
    "[sides][bass][air]amix=inputs=3:normalize=0,pan=stereo|c0=c0|c1=c0,volume={music}[music];"
    "[d]volume={voice}[own];"
    "[music][own]amix=inputs=2:normalize=0,alimiter=level=disabled[out]"
)
SILENT_DB = -55.0       # sides quieter than this at their loudest: the song is mono


class KaraokeMaker(QThread):
    """Writes the changed version of source (a file or a stream's link) to target."""

    done = Signal(str)          # target
    failed = Signal(str)        # reason, in words for the user

    def __init__(self, ffmpeg: str, source: str, target: Path, want: SoundWant, logger: logging.Logger) -> None:
        super().__init__()
        self.want = want
        _item, voice, key, gains = want
        self.karaoke = voice is not None
        tail = sound_filter(key, gains)
        if voice is None:
            self.filter = f"[0:a:0]{tail}[out]"
        else:
            self.filter = FILTER.format(voice=voice / 100, music=1 - voice / 100)
            if tail:
                self.filter = self.filter.removesuffix("[out]") + f"[sung];[sung]{tail}[out]"
        self.ffmpeg, self.source, self.target, self.logger = ffmpeg, source, target, logger
        self._cancelled = False
        self._process: subprocess.Popen[str] | None = None

    def cancel(self) -> None:
        self._cancelled = True
        if self._process is not None:
            self._process.kill()

    def run(self) -> None:
        command = [self.ffmpeg, "-y", "-hide_banner", "-nostdin", "-nostats", "-i", self.source,
                   "-filter_complex", self.filter, "-map", "[out]", "-t", str(LONGEST_MS // 1000), "-c:a", "flac", "-compression_level", "0", str(self.target)]
        try:
            with subprocess.Popen(command, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True,
                                  encoding="utf-8", errors="replace", creationflags=NO_WINDOW) as process:
                self._process = process
                if self._cancelled:         # asked to stop before there was a process to stop
                    process.kill()
                assert process.stderr is not None
                log = process.stderr.read()
        except OSError as exc:
            process, log = None, str(exc)
        if self._cancelled:
            return
        if process is None or process.returncode != 0:
            self.logger.error("Karaoke failed for %s: %s", self.source, log[-500:])
            self.failed.emit("Karaoke isn't available for this one" if self.karaoke
                             else "The sound of this one can't be changed")
            return
        if not self.karaoke:
            self.done.emit(str(self.target))
            return
        loudest = re.search(r"max_volume: (-?[\d.]+|-inf) dB", log)
        if loudest is None or float(loudest.group(1)) < SILENT_DB:
            self.failed.emit("This recording is mono, so the singing can't be turned down")
            return
        self.done.emit(str(self.target))
