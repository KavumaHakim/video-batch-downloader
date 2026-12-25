"""The Following tab: channels, artists and playlists whose new uploads are watched for."""

from __future__ import annotations

import json
import logging
import re
import threading
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any, Callable
from urllib.parse import quote_plus

from PySide6.QtCore import QModelIndex, Qt, QThread, Signal
from PySide6.QtWidgets import (
    QHBoxLayout, QLabel, QLineEdit, QListWidget, QListWidgetItem, QPushButton, QVBoxLayout, QWidget,
)

import worker_threads
from cards import Card, CardList, Images
from downloader import PlaylistEntry, clean_error, expand_playlist
from search import format_views

CHECK_EVERY = 6 * 60 * 60
# A channel lists its newest uploads first, so this many are enough to find what is new.
CHANNEL_LOOK = 15
# shortcut: how far back a look goes when all of those are new; raise it if a channel puts up more than this at once.
CHANNEL_LOOK_BACK = 200
CHANNEL_LINK = re.compile(r"youtube\.com/(?:@|channel/|c/|user/)", re.I)
MAX_TRIES = 3


@dataclass
class Upload:
    url: str
    title: str
    thumbnail: str = ""
    tries: int = 0              # how often it was sent to the queue by itself


@dataclass
class Follow:
    url: str
    title: str
    auto: bool = False          # download what is new, instead of only telling
    seen: list[str] = field(default_factory=list)
    news: list[Upload] = field(default_factory=list)

    def update(self, entries: list[PlaylistEntry]) -> list[Upload]:
        """Take in what is there now, newest first, and return what was not there before."""
        known = set(self.seen)
        fresh = [Upload(e.url, e.title or e.url, e.thumbnail) for e in entries if e.watchable and e.url not in known]
        self.seen = ([u.url for u in fresh] + self.seen)[:5000]
        self.news = (fresh + self.news)[:CHANNEL_LOOK_BACK]
        return fresh


def newest(url: str, seen: list[str], read: Callable[[int], list[PlaylistEntry]]) -> list[PlaylistEntry]:
    """What a followed link holds: all of a playlist, or a channel's uploads since the last look."""
    if not CHANNEL_LINK.search(url):
        return read(0)
    entries = read(CHANNEL_LOOK)
    if not entries or not seen or any(e.url in seen for e in entries):
        return entries
    further = read(CHANNEL_LOOK_BACK)
    # Up to the first known one: what follows it is old, whether it was seen or not.
    known = next((i for i, e in enumerate(further) if e.url in seen), 0)
    return further[:known] or entries


def load(path: Path) -> list[Follow]:
    try:
        return [Follow(str(f["url"]), str(f["title"]), bool(f.get("auto")), [str(u) for u in f.get("seen", [])],
                       [Upload(str(u["url"]), str(u["title"]), str(u.get("thumbnail", "")), int(u.get("tries", 0)))
                        for u in f.get("news", [])])
                for f in json.loads(path.read_text(encoding="utf-8"))]
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return []


def find_channels(name: str) -> list[tuple[str, str, int]]:
    """(link, name, subscribers) of YouTube channels with that name, the most followed first."""
    from downloader import yt_dlp

    # sp= is the search page's own "Channels only" filter.
    url = f"https://www.youtube.com/results?search_query={quote_plus(name)}&sp=EgIQAg%3D%3D"
    with yt_dlp.YoutubeDL({"quiet": True, "no_warnings": True, "extract_flat": True, "playlistend": 12}) as ydl:
        entries = (ydl.extract_info(url, download=False) or {}).get("entries") or []
    found = [(str(e["url"]), str(e["title"]), int(e.get("channel_follower_count") or 0))
             for e in entries if e and e.get("url") and e.get("title")]
    return sorted(found, key=lambda channel: -channel[2])


class Work(QThread):
    """Runs one function off the GUI thread."""

    done = Signal(object)
    failed = Signal(str)

    def __init__(self, work: Callable[[], Any]) -> None:
        super().__init__()
        self._work = work

    def run(self) -> None:
        try:
            result = self._work()
        except Exception as exc:
            self.failed.emit(clean_error(exc) or exc.__class__.__name__)
        else:
            self.done.emit(result)


class FollowingPage(QWidget):
    found = Signal(list)                        # [(channel, Upload)] that are new
    download_requested = Signal(list, bool)     # [(channel, Upload)], and whether by itself
    play_requested = Signal(list)               # [Upload]

    def __init__(self, path: Path, logger: logging.Logger, images: Images | None = None) -> None:
        super().__init__()
        self.path, self.logger = path, logger
        self.follows = load(path)
        self._cancel = threading.Event()
        self._checking = False
        self._last_check = path.stat().st_mtime if path.is_file() else 0.0

        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(12)
        words = QVBoxLayout()
        words.setSpacing(0)
        words.addWidget(self._named("Following", "title"))
        words.addWidget(self._muted("New uploads from the people you like."))
        layout.addLayout(words)
        row = QHBoxLayout()
        self.query = QLineEdit()
        self.query.setPlaceholderText("Name of an artist or channel, or a channel or playlist link")
        self.query.returnPressed.connect(self._find)
        row.addWidget(self.query, 1)
        self.find_btn = QPushButton("Find")
        self.find_btn.setObjectName("primary")
        self.find_btn.clicked.connect(self._find)
        row.addWidget(self.find_btn)
        layout.addLayout(row)
        self.status = self._muted("Follow someone to hear about their new uploads, or have them downloaded for you.")
        layout.addWidget(self.status)

        self.channels = QListWidget()
        self.channels.setMaximumHeight(170)
        self.channels.itemActivated.connect(self._follow_row)
        layout.addWidget(self.channels)
        self.follow_btn = QPushButton("Follow")
        self.follow_btn.clicked.connect(lambda: self._follow_row(self.channels.currentItem()))
        layout.addWidget(self.follow_btn, 0, Qt.AlignmentFlag.AlignRight)
        self._show_channels([])

        columns = QHBoxLayout()
        columns.setSpacing(16)
        left = QVBoxLayout()
        left.addWidget(self._named("You follow", "heading"))
        left.addWidget(self._muted("Tick someone to save their new uploads by themselves."))
        self.list = QListWidget()
        self.list.itemChanged.connect(self._ticked)
        left.addWidget(self.list, 1)
        buttons = QHBoxLayout()
        self.remove_btn = QPushButton("Stop following")
        self.remove_btn.clicked.connect(self._remove)
        self.check_btn = QPushButton("Check now")
        self.check_btn.clicked.connect(lambda: self.check(manual=True))
        buttons.addWidget(self.remove_btn)
        buttons.addStretch(1)
        buttons.addWidget(self.check_btn)
        left.addLayout(buttons)
        right = QVBoxLayout()
        self.news_title = self._named("New uploads", "heading")
        right.addWidget(self.news_title)
        right.addWidget(self._muted("Pick some to download only those."))
        self.news = CardList(self._card, images or Images(self))
        self.news.setAccessibleName("New uploads")
        self.news.cards.clicked.connect(lambda index, _action: self.play_requested.emit([index.data(Qt.ItemDataRole.UserRole)[1]]))
        self.news.itemActivated.connect(lambda item: self.play_requested.emit([item.data(Qt.ItemDataRole.UserRole)[1]]))
        self.news.itemSelectionChanged.connect(self._update_buttons)
        right.addWidget(self.news, 1)
        buttons = QHBoxLayout()
        self.clear_btn = QPushButton("Clear")
        self.clear_btn.clicked.connect(self._clear_news)
        self.download_btn = QPushButton("Download all")
        self.download_btn.clicked.connect(self._download)
        buttons.addWidget(self.clear_btn)
        buttons.addStretch(1)
        buttons.addWidget(self.download_btn)
        right.addLayout(buttons)
        columns.addLayout(right, 3)
        columns.addLayout(left, 2)
        layout.addLayout(columns, 1)
        for box in (self.channels, self.list):
            box.setObjectName("plain")
        self._refresh()

    @staticmethod
    def _card(index: QModelIndex) -> Card:
        name, upload = index.data(Qt.ItemDataRole.UserRole)
        return Card(upload.title, name, upload.thumbnail, buttons=(("play", "Play"),))

    @staticmethod
    def _named(text: str, name: str) -> QLabel:
        label = QLabel(text)
        label.setObjectName(name)
        return label

    @staticmethod
    def _muted(text: str) -> QLabel:
        label = QLabel(text)
        label.setObjectName("muted")
        label.setWordWrap(True)
        return label

    @property
    def news_count(self) -> int:
        return sum(len(follow.news) for follow in self.follows)

    # ---------------------------------------------------------------- lists
    def _save(self) -> None:
        part = self.path.with_suffix(".part")
        try:
            part.write_text(json.dumps([asdict(f) for f in self.follows], ensure_ascii=False), encoding="utf-8")
            part.replace(self.path)
        except OSError as exc:
            self.logger.error("Failed to save what is followed: %s", exc)

    def _refresh(self) -> None:
        self.list.blockSignals(True)
        self.list.clear()
        for follow in self.follows:
            item = QListWidgetItem(follow.title)
            item.setToolTip(follow.url)
            item.setFlags(item.flags() | Qt.ItemFlag.ItemIsUserCheckable)
            item.setCheckState(Qt.CheckState.Checked if follow.auto else Qt.CheckState.Unchecked)
            self.list.addItem(item)
        self.list.blockSignals(False)
        self.news.clear()
        for follow in self.follows:
            for upload in follow.news:
                item = QListWidgetItem(f"{upload.title}  ·  {follow.title}")
                item.setData(Qt.ItemDataRole.UserRole, (follow.title, upload))
                self.news.addItem(item)
        self._update_buttons()

    def _update_buttons(self) -> None:
        picked = len(self.news.selectedItems())
        self.download_btn.setText(f"Download {picked}" if picked else "Download all")
        self.download_btn.setEnabled(self.news.count() > 0)
        self.news_title.setText(f"{self.news.count()} new" if self.news.count() else "Nothing new yet")
        self.clear_btn.setEnabled(self.news.count() > 0)
        self.remove_btn.setEnabled(bool(self.follows))
        self.check_btn.setEnabled(bool(self.follows) and not self._checking)

    def _ticked(self, item: QListWidgetItem) -> None:
        follow = self.follows[self.list.row(item)]
        follow.auto = item.checkState() == Qt.CheckState.Checked
        self._save()

    def _remove(self) -> None:
        row = self.list.currentRow()
        if row < 0:
            self.status.setText("Click the one to stop following first.")
            return
        gone = self.follows.pop(row)
        self._save()
        self._refresh()
        self.status.setText(f"No longer following {gone.title}.")
        self.found.emit([])

    def _clear_news(self) -> None:
        for follow in self.follows:
            follow.news = []
        self._save()
        self._refresh()
        self.found.emit([])

    def _download(self) -> None:
        items = self.news.selectedItems() or [self.news.item(i) for i in range(self.news.count())]
        self.download_requested.emit([item.data(Qt.ItemDataRole.UserRole) for item in items], False)

    def downloaded(self, url: str) -> bool:
        """Something finished downloading: it is no longer news. True when it was."""
        hit = False
        for follow in self.follows:
            kept = [upload for upload in follow.news if upload.url != url]
            hit = hit or len(kept) != len(follow.news)
            follow.news = kept
        if hit:
            self._save()
            self._refresh()
        return hit

    # --------------------------------------------------------------- adding
    def _run(self, work: Callable[[], Any], done: Callable[[Any], None], failed: Callable[[str], None]) -> None:
        worker = Work(work)
        worker.done.connect(done)
        worker.failed.connect(failed)
        worker.finished.connect(worker.deleteLater)
        worker_threads.track(worker, self._cancel.set)
        worker.start()

    def _busy(self, busy: bool) -> None:
        self.find_btn.setEnabled(not busy)
        self.follow_btn.setEnabled(not busy)

    def _failed(self, message: str) -> None:
        self._busy(False)
        self.status.setText(message)

    def _show_channels(self, channels: list[tuple[str, str, int]]) -> None:
        self.channels.clear()
        for url, title, subscribers in channels:
            item = QListWidgetItem(f"{title}  ·  {format_views(subscribers)} subscribers" if subscribers else title)
            item.setData(Qt.ItemDataRole.UserRole, (url, title))
            self.channels.addItem(item)
        self.channels.setCurrentRow(0)
        self.channels.setVisible(bool(channels))
        self.follow_btn.setVisible(bool(channels))

    def _find(self) -> None:
        text = self.query.text().strip()
        if not text or not self.find_btn.isEnabled():
            return
        link = re.search(r"https?://\S+", text)
        if link:
            self._follow(link.group(0), "")
            return
        self._busy(True)
        self._show_channels([])
        self.status.setText(f"Looking for “{text}”…")

        def done(channels: list[tuple[str, str, int]]) -> None:
            self._busy(False)
            self._show_channels(channels)
            self.status.setText("Pick the right one." if channels else "No channel found with that name.")

        self._run(lambda: find_channels(text), done, self._failed)

    def _follow_row(self, item: QListWidgetItem | None) -> None:
        if item is not None and self.find_btn.isEnabled():
            self._follow(*item.data(Qt.ItemDataRole.UserRole))

    def _follow(self, url: str, title: str) -> None:
        if any(follow.url == url for follow in self.follows):
            self.status.setText("You already follow that one.")
            return
        self._busy(True)
        self.status.setText(f"Following {title or 'that link'}…")
        limit = CHANNEL_LOOK * 4 if CHANNEL_LINK.search(url) else 0

        def done(entries: list[PlaylistEntry]) -> None:
            self._busy(False)
            if not entries:
                self.status.setText("That link holds no list of videos. Use a channel or a playlist.")
                return
            follow = Follow(url, title or entries[0].playlist_title or url)
            follow.update(entries)
            follow.news = []            # what is there already is not news
            self.follows.append(follow)
            self._save()
            self._refresh()
            self._show_channels([])
            self.query.clear()
            self.status.setText(f"Following {follow.title}. New uploads show up here.")

        self._run(lambda: expand_playlist(url, self.logger, limit, self._cancel), done, self._failed)

    # ------------------------------------------------------------- checking
    def check_if_due(self) -> None:
        if self.follows and time.time() - self._last_check > CHECK_EVERY:
            self.check()

    def check(self, manual: bool = False) -> None:
        if self._checking or not self.follows:
            return
        self._checking = True
        self._update_buttons()
        if manual:
            self.status.setText("Looking for new uploads…")
        links = [(follow.url, list(follow.seen)) for follow in self.follows]

        def look() -> dict[str, list[PlaylistEntry]]:
            read = {}
            for url, seen in links:
                if self._cancel.is_set():
                    break
                try:
                    read[url] = newest(url, seen, lambda limit: expand_playlist(url, self.logger, limit, self._cancel))
                except Exception as exc:
                    self.logger.warning("Could not look at %s: %s", url, clean_error(exc))
            return read

        self._run(look, lambda read: self._checked(read, manual), self._failed)

    def _checked(self, read: dict[str, list[PlaylistEntry]], manual: bool) -> None:
        self._checking = False
        fresh = [(follow.title, upload) for follow in self.follows if follow.url in read
                 for upload in follow.update(read[follow.url])]
        if read:
            self._last_check = time.time()
        automatic = []
        for follow in self.follows:
            for upload in follow.news:
                if follow.auto and upload.tries < MAX_TRIES:
                    upload.tries += 1
                    automatic.append((follow.title, upload))
        if read:
            self._save()
        self._refresh()
        if manual:
            self.status.setText("Could not check. Are you online?" if not read else
                                f"{len(fresh)} new." if fresh else "Nothing new.")
        if fresh:
            self.found.emit(fresh)
        if automatic:
            self.download_requested.emit(automatic, True)
