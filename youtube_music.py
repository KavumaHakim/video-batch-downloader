"""Finds the song a Spotify link names on YouTube Music.

Its Songs search lists the recordings themselves. YouTube's own search puts the
"Official Video" first, which often has a longer intro, talking or other sounds
in it. The Android app's YtMusic.kt does the same.
"""

from __future__ import annotations

import json
import logging
import re
import threading
import time
from typing import Any, Iterator, Optional
from urllib.request import Request, urlopen

from search import SearchResult, search_videos
from song_info import clean, norm, tidy_title

SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
# Generic browser client string: nothing here identifies the person running the app.
USER_AGENT = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
SONGS_FILTER = "EgWKAQIIAWoMEA4QChADEAQQCRAF"     # what the web client sends for its "Songs" chip
TIMEOUT = 8
REFUSED_PAUSE = 5 * 60
TARGET = "ytsearch1:"

_VERSIONS = re.compile(r"\b(live|acoustic|remix|mix|extended|instrumental|karaoke|cover|slowed|sped up|nightcore)\b")
_OFFICIAL_VIDEO = re.compile(
    r"\b(official|oficial|officiel|music|hd|4k)\W+(\w+\W+)?(video|clip)|\b(video|clip)\W+(oficial|officiel)|\bm/?v\b|[(\[]\s*video\s*[)\]]",
    re.I)
_NOT_ONE = re.compile(r"\b(lyrics?|audio)\b", re.I)

_found: dict[str, str] = {}
_replaced: set[str] = set()
_replacing = threading.Lock()
_refused_until = 0.0


def watch_url(target: str, logger: Optional[logging.Logger] = None) -> str:
    """The page to save or play for "ytsearch1:artist title"; any other link comes back as it is. Blocking."""
    if not target.startswith(TARGET):
        return target
    if target in _found:
        return _found[target]
    query = target[len(TARGET):]
    refused = False
    url: Optional[str] = None
    try:
        url = find_song(query)
    except (OSError, ValueError) as exc:
        refused = True
        if logger:
            logger.warning("YouTube Music did not answer for %r: %s", query, exc)
    if url is None:
        url = _find_video(query, logger)
        if url is None:
            return target           # yt-dlp and the backup each have a search of their own
    if not refused:                 # else the song is asked for again next time
        _found[target] = url
    if logger:
        logger.info("Matched %r with %s", query, url)
    return url


def rematch(target: str, failed: str, logger: Optional[logging.Logger] = None) -> bool:
    """Swaps a match that would not download, perhaps blocked in this country, for a video of the song. Once each.

    True when there is another one than [failed] to try, also when the same song in another playlist found it.
    """
    with _replacing:
        if target not in _found:
            return False
        if target not in _replaced:
            _replaced.add(target)
            _found[target] = _find_video(target[len(TARGET):], logger) or _found[target]
        return _found[target] != failed


def find_song(query: str) -> Optional[str]:
    """The page of the song "artist title" names, or None when YouTube Music lacks it."""
    global _refused_until
    if time.monotonic() < _refused_until:
        raise OSError("it is refusing searches for now")
    try:
        # Commas and "(with …)" throw its search off; the full words are the second try.
        for words in dict.fromkeys((plain_words(query), query)):
            for video_id, title, artist in _songs(words)[:5]:
                if is_match(title, artist, query):
                    return f"https://music.youtube.com/watch?v={video_id}"
    except OSError:
        _refused_until = time.monotonic() + REFUSED_PAUSE       # songs must not each wait for a refusal
        raise
    return None


def plain_words(query: str) -> str:
    query = re.sub(r"\s*[(\[](feat|ft|with)\b[^)\]]*[)\]]", "", query, flags=re.I)
    return " ".join(re.sub(r"[^\w\s'’.&$-]", " ", query).split()) or query


def is_match(title: str, artist: str, query: str) -> bool:
    """The search always answers with something, so a song it lacks comes back as another one."""
    def versions(text: str) -> set[str]:
        return set(_VERSIONS.findall(text.lower()))

    wanted = norm(query)
    singer, name = clean(artist, tidy_title(title))
    singers = [norm(part) for part in (singer, *re.split(r",|&| x | and ", artist))]
    return (bool(norm(name)) and norm(name) in wanted and versions(f"{artist} {title}") == versions(query)
            and any(s and s in wanted for s in singers))


def best_video(results: list[SearchResult], query: str) -> Optional[SearchResult]:
    """The first upload of the song that is not its official video; failing that, the first result."""
    return next((r for r in results if (not _OFFICIAL_VIDEO.search(r.title) or _NOT_ONE.search(r.title))
                 and is_match(r.title, r.uploader, query)), results[0] if results else None)


def _find_video(query: str, logger: Optional[logging.Logger]) -> Optional[str]:
    try:
        found = best_video(search_videos(query, "ytsearch", 10, logger), query)
    except Exception as exc:        # whatever yt-dlp raises
        if logger:
            logger.warning("YouTube did not answer for %r: %s", query, exc)
        return None
    return found.url if found else None


def _songs(query: str) -> list[tuple[str, str, str]]:
    """(video id, title, artist) of the songs found."""
    body = {"query": query, "params": SONGS_FILTER, "context": {"client": {
        "clientName": "WEB_REMIX", "clientVersion": "1.20241127.01.00", "hl": "en", "gl": "US"}}}
    request = Request(SEARCH_URL, data=json.dumps(body).encode("utf-8"), headers={
        "Content-Type": "application/json", "User-Agent": USER_AGENT, "Origin": "https://music.youtube.com"})
    with urlopen(request, timeout=TIMEOUT) as response:
        data = json.loads(response.read().decode("utf-8"))
    songs = []
    for item in _find(data, "musicResponsiveListItemRenderer"):
        columns = [_text(column) for column in _find(item.get("flexColumns"), "text")]
        video_id = (item.get("playlistItemData") or {}).get("videoId")
        if video_id and len(columns) > 1:
            songs.append((video_id, columns[0], columns[1].split(" • ")[0]))    # "Artist • Album • 3:05"
    return songs


def _text(value: dict[str, Any]) -> str:
    return "".join(str(run.get("text") or "") for run in value.get("runs") or [])


def _find(root: Any, key: str) -> Iterator[dict[str, Any]]:
    """Every object stored under key, anywhere in the answer."""
    if isinstance(root, dict):
        for name, value in root.items():
            if name == key and isinstance(value, dict):
                yield value
            else:
                yield from _find(value, key)
    elif isinstance(root, list):
        for value in root:
            yield from _find(value, key)


if __name__ == "__main__":
    # Self-check: python youtube_music.py
    assert is_match("Die With A Smile", "Lady Gaga & Bruno Mars", "Lady Gaga, Bruno Mars Die With A Smile")
    assert is_match("Calm Down", "Rema & Selena Gomez", "Rema, Selena Gomez Calm Down (with Selena Gomez)")
    assert is_match("Yesterday (Remastered 2009)", "The Beatles", "The Beatles Yesterday - Remastered 2009")
    assert not is_match("Someone Like You", "Adele", "Adele Hello")
    assert not is_match("Hello", "Lionel Richie", "Adele Hello")
    assert not is_match("Hello (Live)", "Adele", "Adele Hello")
    assert not is_match("Hello", "Adele", "Adele Hello - Remix")
    assert plain_words("Rema, Selena Gomez Calm Down (with Selena Gomez)") == "Rema Selena Gomez Calm Down"

    def upload(title: str, uploader: str) -> SearchResult:
        return SearchResult(title, title, "YouTube", uploader)

    uploads = [upload("Adele - Hello (Official Music Video)", "AdeleVEVO"), upload("Adele - Hello (Live at the NRJ Awards)", "AdeleVEVO"),
               upload("Hello", "Someone Else"), upload("Adele - Hello (Lyrics)", "7clouds")]
    assert best_video(uploads, "Adele Hello") is uploads[3]
    assert best_video(uploads[:3], "Adele Hello") is uploads[0]     # better than no song at all
    assert best_video([], "Adele Hello") is None
    assert not _OFFICIAL_VIDEO.search("Adele - Hello (Official Audio)")

    from unittest import mock
    with mock.patch(f"{__name__}._songs", return_value=[("abc", "Hello", "Adele")]) as asked:
        assert watch_url("ytsearch1:Adele Hello") == "https://music.youtube.com/watch?v=abc" == watch_url("ytsearch1:Adele Hello")
        assert asked.call_count == 1 and watch_url("https://youtu.be/x") == "https://youtu.be/x"
    with mock.patch(f"{__name__}.search_videos", return_value=uploads):
        song = watch_url("ytsearch1:Adele Hello")
        assert rematch("ytsearch1:Adele Hello", song) and watch_url("ytsearch1:Adele Hello") == uploads[3].url
        assert rematch("ytsearch1:Adele Hello", song)       # the same song in another playlist, failing at the same time
        assert not rematch("ytsearch1:Adele Hello", uploads[3].url) and not rematch("https://youtu.be/x", "https://youtu.be/x")
        with mock.patch(f"{__name__}._songs", side_effect=OSError("refused")):
            assert watch_url("ytsearch1:Adele Skyfall") == uploads[0].url and "ytsearch1:Adele Skyfall" not in _found
    print("ok")
