"""The real album cover (iTunes Search API) and lyrics (LRCLIB) for a song.

YouTube gives a video title and a channel; these services want an artist and
a song name, so the title is cleaned first. Both are free and need no key;
only the song's artist, title and length are sent. The Android app's
SongInfo.kt does the same.
"""

from __future__ import annotations

import hashlib
import json
import re
import sys
from pathlib import Path
from typing import Any, Optional
from urllib.parse import urlencode
from urllib.request import Request, urlopen

USER_AGENT = "VideoBatchDownloader (github.com/kavumahakim)"
TIMEOUT = 15
# Found lyrics are kept beside the app (like settings.json) so they still show offline.
LYRICS_DIR = (Path(sys.executable).resolve().parent if getattr(sys, "frozen", False)
              else Path(__file__).resolve().parent) / "lyrics"

# shortcut: in-memory caches for the life of the process, fine for a few hundred songs.
_covers: dict[str, str] = {}
_lyrics: dict[str, Optional[dict[str, Any]]] = {}

_TOPIC = re.compile(r"\s*-\s*Topic$|VEVO$|\s+Official$", re.I)
_NOISE = re.compile(
    r"\s*[(\[][^)\]]*(official|video|audio|lyric|visuali[sz]er|\bhd\b|4k|\bmv\b|remaster|explicit)[^)\]]*[)\]]",
    re.I)
_FEAT = re.compile(r"\s*[(\[]?\s*\b(feat\.?|ft\.?|featuring)\s[^)\]]*[)\]]?", re.I)
_VERSION = re.compile(r"^(live\b|acoustic|.*\b(remix|mix|edit|version|remaster(ed)?)$)", re.I)
_LRC_TAG = re.compile(r"\[(\d+):(\d+(?:\.\d+)?)]")
_LRC_TAG_RUN = re.compile(r"^\s*(\[[^\]]*]\s*)+")


# What uploaders add to a song's name in a file: "(Official Video)", "[4K]", "| Official Music Video HD".
_LABEL = (r"(?:official|oficial|officiel(?:le)?|offizielles?|ufficiale|videoclip(?:e)?|video|clipe?|audio|lyrics?|"
          r"visuali[sz]er|m[/⧸_]?v|hd|hq|uhd|[48]k|\d{3,4}p)")
_FILLER = r"(?:music|version|full|new|with|the|and)"
_LABELS_ONLY = re.compile(rf"(?=.*\b{_LABEL}\b)(?:\b(?:{_LABEL}|{_FILLER})\b|[\W_])+", re.I)
_LABELLED = re.compile(rf"\bofficial\b.*\b(?:video|audio|visuali[sz]er)\b", re.I)
_BRACKETS = re.compile(r"\s*[(\[{【（]([^()\[\]{}【】（）]*)[)\]}】）]")
_LABEL_TAIL = re.compile(
    rf"(?:\W+official\s+|\s*[-–—|｜:：]\s*(?=(?:music|lyrics?)\s+video))(?:\b(?:music|{_LABEL})\b\W*)+$", re.I)


def is_video_frame(url: str) -> bool:
    """A YouTube video still rather than an album cover (YouTube Music's covers live elsewhere)."""
    return not url or "ytimg.com" in url


def clean(artist: str, title: str) -> tuple[str, str]:
    """The artist and song name a music service would use for a YouTube upload."""
    topic = artist.strip().lower().endswith("- topic")
    a = _TOPIC.sub("", artist).strip()
    t = _NOISE.sub("", title.split(" | ")[0]).strip()
    # "Song - Live" or "Song - 2011 Remaster" names a version, not an artist.
    if not topic and " - " in t and not _VERSION.search(t.split(" - ", 1)[1]):
        a, t = (part.strip() for part in t.split(" - ", 1))
    t = _NOISE.sub("", _FEAT.sub("", t)).strip().strip("\"'“”")
    a = re.split(r" & |, | x ", _FEAT.sub("", a))[0].strip()
    return a, t


def tidy_title(title: str) -> str:
    """The title without "(Official Video)" and the like, for a file's name. "(Live)" and "(Remix)" stay."""
    def tidy(match: re.Match[str]) -> str:
        words = match[1]
        if _LABELS_ONLY.fullmatch(words):
            return ""
        if not _LABELLED.search(words):
            return match[0]
        # "(Official Live Video)" is still a live one.
        rest = " ".join(re.sub(rf"\b(?:music|{_LABEL})\b", " ", words, flags=re.I).split()).strip(" -|,/")
        return f" ({rest})"

    short = _LABEL_TAIL.sub("", _BRACKETS.sub(tidy, title))
    return " ".join(short.split()).strip(" -–—|｜") or title


def parse_lrc(text: str) -> list[tuple[int, str]]:
    """"[01:02.50] line" → (62500 ms, "line"); a line may carry several tags. Untimed lines are dropped."""
    out: list[tuple[int, str]] = []
    for line in text.splitlines():
        position, times = 0, []
        while (match := _LRC_TAG.match(line, position)):
            times.append(int(match[1]) * 60_000 + int(float(match[2]) * 1000))
            position = match.end()
        out.extend((ms, line[position:].strip()) for ms in times)
    return sorted(out, key=lambda pair: pair[0])


def lrc_stamp(ms: int) -> str:
    """62500 → "[01:02.50]"."""
    cs = max(0, ms) // 10
    return f"[{cs // 6000:02d}:{cs // 100 % 60:02d}.{cs % 100:02d}]"


def as_text(found: Optional[dict[str, Any]]) -> str:
    """Lyrics as editable text: one "[mm:ss.xx] words" line each when timed, else the plain words."""
    if not found:
        return ""
    if found["lines"]:
        return "\n".join(f"{lrc_stamp(ms)} {words}".rstrip() for ms, words in found["lines"])
    return found["plain"]


def stamp_line(text: str, cursor: int, ms: int) -> tuple[str, int]:
    """Puts the time ms at the start of the cursor's line (replacing any there) and moves to the next line."""
    start = text.rfind("\n", 0, cursor) + 1
    end = text.find("\n", start)
    end = len(text) if end < 0 else end
    line = f"{lrc_stamp(ms)} {_LRC_TAG_RUN.sub('', text[start:end]).strip()}".rstrip()
    text = text[:start] + line + text[end:]
    after = start + len(line)
    return text, min(after + 1, len(text)) if after < len(text) else after


def norm(text: str) -> str:
    return "".join(ch for ch in re.sub(r"\s*[(\[].*?[)\]]", "", text).lower() if ch.isalnum())


def _same_name(found: str, wanted: str) -> bool:
    f, w = norm(found), norm(wanted)
    return bool(f and w) and (f.startswith(w) or w.startswith(f))


def _get(url: str) -> Any:
    with urlopen(Request(url, headers={"User-Agent": USER_AGENT}), timeout=TIMEOUT) as response:
        return json.loads(response.read().decode("utf-8"))


def cover(artist: str, title: str, duration: Optional[float] = None) -> Optional[str]:
    """The album cover's URL at 1000 px, or None when no release matches closely. Blocking."""
    a, t = clean(artist, title)
    if not t:
        return None
    key = f"{a}|{t}"
    if key in _covers:
        return _covers[key] or None
    try:
        results = _get("https://itunes.apple.com/search?" + urlencode(
            {"media": "music", "entity": "song", "limit": 10, "term": f"{a} {t}".strip()})).get("results") or []
    except Exception:
        return None             # offline: ask again next time
    url = ""
    for r in results:
        if (_same_name(r.get("trackName", ""), t) and (not a or _same_name(r.get("artistName", ""), a))
                and (not duration or abs((r.get("trackTimeMillis") or 0) / 1000 - duration) <= 15)):
            url = (r.get("artworkUrl100") or "").replace("100x100bb", "1000x1000bb")
            break
    _covers[key] = url
    return url or None


def _lyrics_file(key: str) -> Path:
    return LYRICS_DIR / (hashlib.sha1(key.encode("utf-8")).hexdigest() + ".json")


def _saved_lyrics(key: str) -> Optional[dict[str, str]]:
    try:
        saved = json.loads(_lyrics_file(key).read_text(encoding="utf-8"))
        return saved if saved.get("key") == key else None
    except (OSError, ValueError, AttributeError):
        return None


def _save_lyrics(key: str, found: dict[str, Any]) -> None:
    try:
        LYRICS_DIR.mkdir(parents=True, exist_ok=True)
        _lyrics_file(key).write_text(json.dumps({"key": key, "synced": found.get("syncedLyrics") or "",
                                                  "plain": found.get("plainLyrics") or ""}), encoding="utf-8")
    except OSError:
        pass                    # a read-only install folder just means no offline copy


def save_own(artist: str, title: str, text: str) -> None:
    """Keeps the user's own lyrics for the song ahead of LRCLIB's; empty text goes back to LRCLIB's."""
    a, t = clean(artist, title)
    if not t:
        return
    key = f"{a}|{t}"
    _lyrics.pop(key, None)
    if not text.strip():
        _lyrics_file(key).unlink(missing_ok=True)
        return
    plain = "\n".join(_LRC_TAG_RUN.sub("", line).strip() for line in text.splitlines())
    synced = text if parse_lrc(text) else ""
    _save_lyrics(key, {"syncedLyrics": synced, "plainLyrics": plain})
    _lyrics[key] = {"lines": parse_lrc(synced), "plain": plain}


def lyrics(artist: str, title: str, duration: Optional[float] = None) -> Optional[dict[str, Any]]:
    """{"lines": [(ms, text)], "plain": str} from LRCLIB, or None when it has none. Blocking."""
    a, t = clean(artist, title)
    if not t:
        return None
    key = f"{a}|{t}"
    if key in _lyrics:
        return _lyrics[key]
    if (saved := _saved_lyrics(key)):
        _lyrics[key] = {"lines": parse_lrc(saved.get("synced", "")), "plain": saved.get("plain", "")}
        return _lyrics[key]
    # An empty artist_name is refused by LRCLIB's exact lookup and narrows its search.
    query = {"track_name": t, **({"artist_name": a} if a else {})}

    def has(entry: Any) -> bool:
        return isinstance(entry, dict) and bool((entry.get("syncedLyrics") or entry.get("plainLyrics") or "").strip())

    try:
        found = None
        if duration:
            # An exact match needs the length; on a miss, search instead.
            try:
                found = _get("https://lrclib.net/api/get?" + urlencode({**query, "duration": int(duration)}))
            except Exception:
                found = None
        if not has(found):
            found = next((e for e in _get("https://lrclib.net/api/search?" + urlencode(query))
                          if has(e) and (not duration or abs((e.get("duration") or 0) - duration) <= 10)), None)
    except Exception:
        return None
    result = None
    if found:
        _save_lyrics(key, found)
        result = {"lines": parse_lrc(found.get("syncedLyrics") or ""), "plain": found.get("plainLyrics") or ""}
    _lyrics[key] = result
    return result


if __name__ == "__main__":
    # Self-check: python song_info.py
    assert clean("AdeleVEVO", "Adele - Hello (Official Music Video)") == ("Adele", "Hello")
    assert clean("Some Uploader", "Adele - Hello [Lyrics] | 4K") == ("Adele", "Hello")
    assert clean("Queen - Topic", "Bohemian Rhapsody - Remastered 2011") == ("Queen", "Bohemian Rhapsody - Remastered 2011")
    assert clean("Drake", "One Dance (feat. Wizkid & Kyla)") == ("Drake", "One Dance")
    assert clean("Oasis", "Wonderwall - Live") == ("Oasis", "Wonderwall - Live")
    for title, short in {
        "Adele - Hello (Official Video)": "Adele - Hello", "Adele - Hello [Official Music Video] [4K]": "Adele - Hello",
        "Hello (Official Lyric Video) (Live)": "Hello (Live)", "Hello (Official Live Video)": "Hello (Live)",
        "Hello (Remix) (Official Video HD)": "Hello (Remix)", "Hello | Official Music Video HD": "Hello",
        "Hello Official Video": "Hello", "Hello - Music Video": "Hello", "Hola (Video Oficial)": "Hola", "Hello (M/V)": "Hello",
        "Hello (Audio) ft. Someone": "Hello ft. Someone", "Hello (feat. Drake) [Official Audio]": "Hello (feat. Drake)",
        "How to Make a Music Video": "How to Make a Music Video", "Video Killed the Radio Star": "Video Killed the Radio Star",
        "Song (Video Game Theme)": "Song (Video Game Theme)", "Official Trailer (2026)": "Official Trailer (2026)",
        "(Official Video)": "(Official Video)", "Hello (Remastered 2011)": "Hello (Remastered 2011)",
        "Hello (The New Version)": "Hello (The New Version)", "24K Magic": "24K Magic",
    }.items():
        assert tidy_title(title) == short, (title, tidy_title(title))
    assert parse_lrc("[ar:Someone]\n[00:01.50]first\n[00:10.00][01:00.00]chorus\n[00:05.25]") == [
        (1500, "first"), (5250, ""), (10_000, "chorus"), (60_000, "chorus")]
    assert lrc_stamp(62_500) == "[01:02.50]" and lrc_stamp(59_999) == "[00:59.99]"
    assert stamp_line("one\n[00:09.00] two\nthree", 0, 1000) == ("[00:01.00] one\n[00:09.00] two\nthree", 15)
    assert stamp_line("[00:01.00] one\n[00:09.00] two", 16, 4200) == ("[00:01.00] one\n[00:04.20] two", 29)
    # Saved lyrics come back without the network.
    import tempfile
    from unittest import mock
    LYRICS_DIR = Path(tempfile.mkdtemp()) / "lyrics"
    hit = {"syncedLyrics": "[00:01.00]hi", "plainLyrics": "hi"}
    with mock.patch(f"{__name__}._get", side_effect=lambda url: hit if "/get?" in url else []):
        assert lyrics("Adele", "Hello", 295) == {"lines": [(1000, "hi")], "plain": "hi"}
    _lyrics.clear()
    with mock.patch(f"{__name__}._get", side_effect=OSError("offline")):
        assert lyrics("AdeleVEVO", "Adele - Hello (Official Music Video)", 295) == {"lines": [(1000, "hi")], "plain": "hi"}
        save_own("Adele", "Hello", "[00:02.00] mine\nuntimed")
        _lyrics.clear()
        assert lyrics("Adele", "Hello", 295) == {"lines": [(2000, "mine")], "plain": "mine\nuntimed"}
        assert as_text(lyrics("Adele", "Hello")) == "[00:02.00] mine"
        save_own("Adele", "Hello", "")
        assert lyrics("Adele", "Hello", 295) is None      # offline, and back to LRCLIB's
    print("ok")
