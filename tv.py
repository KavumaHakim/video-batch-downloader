"""The TV tab: free live channels from iptv-org (github.com/iptv-org/iptv) and Free-TV (github.com/Free-TV/IPTV).

The app only reads their lists; a channel plays straight from whoever sends it.
The Android app's Tv.kt does the same.
"""

from __future__ import annotations

import functools
import json
import logging
import re
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from urllib.error import HTTPError
from urllib.request import urlopen

from PySide6.QtCore import QLocale, QModelIndex, Qt, Signal
from PySide6.QtWidgets import QButtonGroup, QComboBox, QHBoxLayout, QLabel, QLineEdit, QListWidgetItem, QPushButton, QVBoxLayout, QWidget

import worker_threads
from cards import Card, CardGrid, Images
from follows import Work
from media_files import PlayItem

# shortcut: the lists there were in December 2026, shared with the Android app. A new or renamed one needs a new
# version of this file, from https://github.com/iptv-org/iptv/blob/master/docs/en/playlists.md and the groups in FREE_TV.
LISTS: dict[str, dict[str, str]] = json.loads(
    (Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent)) / "assets" / "tv" / "lists.json")
    .read_text(encoding="utf-8"))
KINDS = {"countries": "Country", "categories": "Category", "languages": "Language", "freetv": "Free-TV list"}
LIST_URL = "https://iptv-org.github.io/iptv/{}.m3u"
FREE_TV = "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"
TIMEOUT = 20

# #EXTINF:-1 tvg-id="KBSTV.ug@SD" tvg-logo="https://…" group-title="News;Music",KBS TV (1080p) [Geo-blocked]
_ENTRY = re.compile(r'#EXTINF:-?\d+((?: [\w-]+="[^"]*")*)\s*,(.*)')
_ATTRIBUTE = re.compile(r'([\w-]+)="([^"]*)"')
_COUNTRY = re.compile(r"\.(\w\w)(?:@|$)")
# Pages with a player on them, and DASH, which Qt can't open.
_NOT_A_STREAM = re.compile(r"\.mpd(?:\?|$)|//(?:www\.)?(?:youtube|twitch|dailymotion|ok)\.\w+/", re.I)
_MARKS = re.compile(r"[\sⒶ-Ⓩ]*$")               # Free-TV's: "HRT 1 Ⓢ Ⓖ" is not in HD, and geo-blocked
_NAME = re.compile(r"(.*?)(?: \((\d+[pi])\))?(?: \[(.+)\])?")


@dataclass(frozen=True)
class Channel:
    name: str
    url: str
    group: str = ""
    logo: str = ""
    detail: str = ""            # "Uganda · News, Music · 1080p · Geo-blocked"


def parse(text: str, home: str = "") -> list[Channel]:
    """The channels of an M3U list that the player can open. What they all share, home, goes without saying."""
    channels = []
    unsaid = ("", "undefined", home.lower())
    entry = None
    for line in map(str.strip, text.splitlines()):
        if line.startswith("#EXTINF"):
            entry = _ENTRY.match(line)
        elif entry and line and not line.startswith("#"):
            about = dict(_ATTRIBUTE.findall(entry[1]))
            marks = _MARKS.search(entry[2])
            name, quality, note = _NAME.fullmatch(entry[2][:marks.start()]).groups()
            entry = None
            if not line.startswith(("http://", "https://")) or _NOT_A_STREAM.search(line):
                continue
            # shortcut: channels that want a certain browser name or referrer are left out (about 7%),
            # as Qt's player can't send one; list them once it can.
            if "http-user-agent" in about or "http-referrer" in about:
                continue
            group = about.get("group-title", "")
            code = _COUNTRY.search(about.get("tvg-id", ""))
            country = LISTS["countries"].get(code[1], "") if code and code[1] != home else ""
            groups = ", ".join(part for part in group.split(";") if part.lower() not in unsaid)
            detail = " · ".join(part for part in (country, groups, quality, note or ("Geo-blocked" if "Ⓖ" in marks[0] else ""))
                                if part and part.lower() not in unsaid)
            channels.append(Channel(name, line, group, about.get("tvg-logo", ""), detail))
    return channels


def _read(url: str) -> str:
    with urlopen(url, timeout=TIMEOUT) as response:
        return response.read().decode("utf-8", "replace")


# Free-TV's groups are all in one file, so it is kept until the app closes. A failure is not kept.
_free_tv = functools.cache(lambda: _read(FREE_TV))


def fetch(path: str) -> list[Channel]:
    """The channels of a list such as "countries/ug", or of a group in Free-TV's only one, such as "freetv/News"."""
    kind, _, name = path.partition("/")
    try:
        if kind == "freetv":
            return [c for c in parse(_free_tv(), name) if c.group == name]
        return parse(_read(LIST_URL.format(path)), name)
    except HTTPError as exc:
        if exc.code == 404:
            return []               # its last channel is gone
        raise


def usual(kind: str) -> str:
    """The list to start with: this PC's own country or language."""
    system = QLocale.system()
    if kind != "languages":
        code = QLocale.territoryToCode(system.territory()).lower().replace("gb", "uk")
        return LISTS["countries"].get(code, "") if kind == "freetv" else code
    return QLocale.languageToCode(system.language(), QLocale.LanguageCodeType.ISO639Part3)


class TvPage(QWidget):
    play_requested = Signal(object)             # a PlayItem

    def __init__(self, logger: logging.Logger, path: str = "", images: Images | None = None) -> None:
        super().__init__()
        self.logger = logger
        self.channels: list[Channel] = []
        self._loading = ""                      # the list asked for; an answer for another one is late

        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(12)
        words = QVBoxLayout()
        words.setSpacing(0)
        title = QLabel("Live TV")
        title.setObjectName("title")
        about = QLabel("Free channels from around the world.")
        about.setObjectName("muted")
        words.addWidget(title)
        words.addWidget(about)
        layout.addLayout(words)
        row = QHBoxLayout()
        row.setSpacing(8)
        self.kinds = QButtonGroup(self)
        for number, name in enumerate(KINDS.values()):
            chip = QPushButton(name)
            chip.setObjectName("chip")
            chip.setCheckable(True)
            chip.setCursor(Qt.CursorShape.PointingHandCursor)
            self.kinds.addButton(chip, number)
            row.addWidget(chip)
        row.addStretch(1)
        layout.addLayout(row)
        row = QHBoxLayout()
        row.setSpacing(8)
        self.group = QComboBox()
        kind, _, code = path.partition("/")
        self.kind = kind if kind in KINDS else "countries"
        self.kinds.button(list(KINDS).index(self.kind)).setChecked(True)
        self._fill(code)
        self.kinds.idClicked.connect(lambda number: self.choose_kind(list(KINDS)[number]))
        self.group.currentIndexChanged.connect(self._load)
        self.group.setMinimumWidth(230)
        row.addWidget(self.group)
        self.query = QLineEdit()
        self.query.setPlaceholderText("Find a channel, a country, or a kind such as news")
        self.query.setClearButtonEnabled(True)
        self.query.textChanged.connect(self._show)
        row.addWidget(self.query, 1)
        layout.addLayout(row)
        self.status = QLabel()
        self.status.setObjectName("muted")
        self.status.setWordWrap(True)
        layout.addWidget(self.status)
        self.list = CardGrid(self._card, images or Images(self), least=200, ratio=0.46, picks=False)
        self.list.setAccessibleName("Channels")
        self.list.itemActivated.connect(self._play)
        layout.addWidget(self.list, 1)

    def showEvent(self, event: Any) -> None:  # noqa: N802 - Qt's name
        super().showEvent(event)
        if not self.channels:
            self._load()            # only once someone looks, and again after a failure

    @staticmethod
    def _card(index: QModelIndex) -> Card:
        channel = index.data(Qt.ItemDataRole.UserRole)
        return Card(channel.name, channel.detail, channel.logo, letters=channel.name.split()[0] if channel.name.strip() else "", whole=True)

    def choose_kind(self, kind: str) -> None:
        """Browse by country, category, language, or Free-TV's own list."""
        self.kind = kind
        self.kinds.button(list(KINDS).index(kind)).setChecked(True)
        self._fill()
        self._load()

    @property
    def path(self) -> str:
        """The chosen list, such as "countries/ug"."""
        return f"{self.kind}/{self.group.currentData()}"

    def _fill(self, code: str = "") -> None:
        """Offer the lists of the chosen kind, starting with that one."""
        kind = self.kind
        self.group.blockSignals(True)
        self.group.clear()
        for key, name in LISTS[kind].items():
            self.group.addItem(name, key)
        self.group.setCurrentIndex(max(0, self.group.findData(code if code in LISTS[kind] else usual(kind))))
        self.group.setAccessibleName(KINDS[kind])
        self.group.blockSignals(False)

    def _load(self) -> None:
        path = self.path
        if path == self._loading:
            return
        self._loading = path
        self.channels = []
        self.list.clear()
        self.status.setText("Loading channels…")
        worker = Work(lambda: fetch(path))
        worker.done.connect(lambda channels: self._loaded(path, channels))
        worker.failed.connect(lambda reason: self._failed(path, reason))
        worker.finished.connect(worker.deleteLater)
        worker_threads.track(worker)
        worker.start()

    def _loaded(self, path: str, channels: list[Channel]) -> None:
        if path != self._loading:
            return
        self._loading = ""
        self.channels = channels
        self._show()

    def _failed(self, path: str, reason: str) -> None:
        self.logger.warning("Could not load the TV channels of %s: %s", path, reason)
        if path == self._loading:
            self._loading = ""
            self.status.setText("Could not load the channels. Are you online?")

    def _show(self) -> None:
        if self._loading:
            return
        words = self.query.text().lower().split()
        self.list.clear()
        for channel in self.channels:
            text = f"{channel.name}  ·  {channel.detail}" if channel.detail else channel.name
            if all(word in text.lower() for word in words):
                item = QListWidgetItem(text)
                item.setData(Qt.ItemDataRole.UserRole, channel)
                self.list.addItem(item)
        count = self.list.count()
        self.status.setText(
            f"No free channels are listed for {self.group.currentText()}." if not self.channels else
            "No channel matches that." if not count else
            f"{count} channel{'s' if count != 1 else ''}. Click one to watch. Not all of them are on air all the time.")

    def _play(self, item: QListWidgetItem) -> None:
        channel = item.data(Qt.ItemDataRole.UserRole)
        self.play_requested.emit(PlayItem(
            title=channel.name, page_url=channel.url, thumbnail=channel.logo, live=True,
            subtitle=f"Live TV  ·  {channel.detail}" if channel.detail else "Live TV"))
