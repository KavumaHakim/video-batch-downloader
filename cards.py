"""Lists drawn as cards: rows for downloads, history and uploads, and picture grids for search and TV.

Every card is painted, not built: a queue or a channel list of a few thousand would otherwise mean tens of
thousands of widgets, and only the handful on screen are ever drawn this way.
"""

from __future__ import annotations

import logging
import time
import zlib
from dataclasses import dataclass
from typing import Any, Callable

from PySide6.QtCore import QEvent, QModelIndex, QObject, QRect, QRectF, QSize, Qt, QTimer, QUrl, Signal
from PySide6.QtGui import QFont, QFontMetrics, QPainter, QPainterPath, QPen, QPixmap, QColor
from PySide6.QtNetwork import QNetworkAccessManager, QNetworkReply, QNetworkRequest
from PySide6.QtWidgets import QAbstractItemView, QListView, QListWidget, QStyle, QStyledItemDelegate, QStyleOptionViewItem

from theme import NIGHT, TILES, color

CENTER = Qt.AlignmentFlag.AlignCenter
LEFT = Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter


@dataclass
class Card:
    title: str
    sub: str = ""
    art: str = ""                                   # a picture's address
    letters: str = ""                               # stands in for the picture; the title's first letter if empty
    tag: str = ""                                   # "Saved", "72%"
    tone: str = ""                                  # the tag's colours: "ok", "warn", "bad", or blue
    progress: float | None = None
    buttons: tuple[tuple[str, str], ...] = ()       # (what a click reports, the words on it)
    badge: str = ""                                 # on a picture's corner, such as its length
    whole: bool = False                             # a logo: shown whole instead of filling the space
    header: bool = False                            # only a heading between cards


class Images(QObject):
    """Pictures from the web, fetched when a card is actually drawn and kept small."""

    arrived = Signal()
    KEEP = 600
    LARGEST = QSize(480, 270)

    def __init__(self, parent: QObject | None = None) -> None:
        super().__init__(parent)
        self._net = QNetworkAccessManager(self)
        self._have: dict[str, QPixmap] = {}
        self._asked: dict[str, float] = {}          # when, so one that fails is not asked for on every repaint
        self._wanted: set[str] = set()
        self._fetch = self._timer(60, self._fetch_wanted)       # after the repaint that asks
        self._tell = self._timer(120, self.arrived.emit)        # one repaint for several that arrive together

    def _timer(self, interval: int, slot: Callable[[], Any]) -> QTimer:
        timer = QTimer(self)
        timer.setSingleShot(True)
        timer.setInterval(interval)
        timer.timeout.connect(slot)
        return timer

    def get(self, url: str) -> QPixmap | None:
        pixmap = self._have.get(url)
        if pixmap is None and url.startswith("http") and time.monotonic() - self._asked.get(url, -60) >= 60:
            self._wanted.add(url)
            self._fetch.start()
        return pixmap

    def _fetch_wanted(self) -> None:
        wanted, self._wanted = self._wanted, set()
        for url in wanted:
            self._asked[url] = time.monotonic()
            reply = self._net.get(QNetworkRequest(QUrl(url)))
            reply.finished.connect(lambda r=reply, u=url: self._done(r, u))

    def _done(self, reply: QNetworkReply, url: str) -> None:
        pixmap = QPixmap()
        if reply.error() == QNetworkReply.NetworkError.NoError and pixmap.loadFromData(reply.readAll()):
            if pixmap.width() > self.LARGEST.width() or pixmap.height() > self.LARGEST.height():
                pixmap = pixmap.scaled(self.LARGEST, Qt.AspectRatioMode.KeepAspectRatioByExpanding,
                                       Qt.TransformationMode.SmoothTransformation)
            while len(self._have) >= self.KEEP:
                oldest = next(iter(self._have))
                del self._have[oldest]
                self._asked.pop(oldest, None)
            self._have[url] = pixmap
            self._tell.start()
        reply.deleteLater()


def rounded(painter: QPainter, rect: QRect | QRectF, radius: float, fill: QColor, edge: QColor | None = None, width: float = 1) -> QPainterPath:
    path = QPainterPath()
    path.addRoundedRect(QRectF(rect).adjusted(.5, .5, -.5, -.5), radius, radius)
    painter.fillPath(path, fill)
    if edge is not None:
        painter.setPen(QPen(edge, width))
        painter.drawPath(path)
    return path


def sized(font: QFont, points: float, bold: bool = False) -> QFont:
    font = QFont(font)
    font.setPointSizeF(points)
    font.setWeight(QFont.Weight.DemiBold if bold else QFont.Weight.Normal)
    return font


class CardDelegate(QStyledItemDelegate):
    """Draws what describe() says of each entry."""

    clicked = Signal(QModelIndex, str)              # one of a card's buttons

    def __init__(self, view: QListWidget, describe: Callable[[QModelIndex], Card | None], images: Images) -> None:
        super().__init__(view)
        self.view, self.describe, self.images = view, describe, images
        self._over: tuple[int, str] = (-1, "")      # the row and button the pointer is over
        images.arrived.connect(view.viewport().update)

    def paint(self, painter: QPainter, option: QStyleOptionViewItem, index: QModelIndex) -> None:
        # An exception between save() and restore() would leave the painter unbalanced, and a card is redrawn
        # constantly, so one bad frame would compound. It is logged, as a windowed build shows no traceback.
        painter.save()
        try:
            card = self.describe(index)
            if card is not None:
                painter.setRenderHints(QPainter.RenderHint.Antialiasing | QPainter.RenderHint.SmoothPixmapTransform)
                self.draw(painter, option, index, card)
        except Exception:
            logging.getLogger("video_batch_downloader").exception("Failed to draw a card")
        finally:
            painter.restore()

    def draw_art(self, painter: QPainter, rect: QRect, card: Card, points: float) -> None:
        pixmap = self.images.get(card.art) if card.art else None
        if pixmap is None or pixmap.isNull():
            tile, ink = TILES[zlib.crc32(card.title.encode("utf-8")) % len(TILES)]
            rounded(painter, rect, 10, QColor(tile))
            painter.setPen(QColor(ink))
            font = sized(painter.font(), points, True)
            painter.setFont(font)
            letters = card.letters or card.title.strip()[:1].upper() or "?"
            painter.drawText(rect, CENTER, QFontMetrics(font).elidedText(letters, Qt.TextElideMode.ElideRight, rect.width() - 16))
            return
        path = rounded(painter, rect, 10, color("track"))
        mode = Qt.AspectRatioMode.KeepAspectRatio if card.whole else Qt.AspectRatioMode.KeepAspectRatioByExpanding
        size = pixmap.size().scaled(rect.size() * (0.76 if card.whole else 1), mode)
        target = QRect(0, 0, size.width(), size.height())
        target.moveCenter(rect.center())
        painter.setClipPath(path, Qt.ClipOperation.IntersectClip)
        painter.drawPixmap(target, pixmap)
        painter.setClipping(False)


class RowDelegate(CardDelegate):
    HEIGHT, HEADER = 86, 48
    ART = QSize(104, 58)

    def sizeHint(self, _option: QStyleOptionViewItem, index: QModelIndex) -> QSize:
        return index.data(Qt.ItemDataRole.SizeHintRole) or QSize(0, self.HEIGHT)

    @staticmethod
    def _card_rect(option: QStyleOptionViewItem) -> QRect:
        return option.rect.adjusted(1, 4, -8, -4)

    def _buttons(self, rect: QRect, card: Card, font: QFont) -> list[tuple[str, str, QRect]]:
        placed, right, metrics = [], rect.right() - 14, QFontMetrics(sized(font, 10, True))
        for key, text in reversed(card.buttons):
            width = max(76, metrics.horizontalAdvance(text) + 30)
            placed.append((key, text, QRect(right - width, rect.center().y() - 18, width, 37)))
            right -= width + 8
        return placed

    def draw(self, painter: QPainter, option: QStyleOptionViewItem, index: QModelIndex, card: Card) -> None:
        base = option.font
        if card.header:
            painter.setFont(sized(base, 14, True))
            painter.setPen(color("ink"))
            painter.drawText(option.rect.adjusted(4, 10, 0, 0), LEFT, card.title)
            return
        rect = self._card_rect(option)
        selected = bool(option.state & QStyle.StateFlag.State_Selected)
        over = index.row() == self._over[0]
        rounded(painter, rect, 16, color("hover" if over else "card"), color("fill" if selected else "line"), 2 if selected else 1)
        art = QRect(rect.left() + 11, rect.center().y() - self.ART.height() // 2 + 1, self.ART.width(), self.ART.height())
        painter.setFont(base)
        self.draw_art(painter, art, card, 16)

        right = rect.right() - 14
        for key, text, place in self._buttons(rect, card, base):
            hot = over and self._over[1] == key
            rounded(painter, place, 11, color("soft" if hot else "card"), color("line"))
            painter.setFont(sized(base, 10, True))
            painter.setPen(color("ink"))
            painter.drawText(place, CENTER, text)
            right = place.left() - 12
        if card.tag:
            font = sized(base, 9.5, True)
            metrics = QFontMetrics(font)
            width, height = metrics.horizontalAdvance(card.tag) + 24, metrics.height() + 8
            place = QRect(right - width, rect.center().y() - height // 2 + 1, width, height)
            back, ink = (card.tone + "bg", card.tone) if card.tone else ("soft", "softink")
            rounded(painter, place, height / 2, color(back))
            painter.setFont(font)
            painter.setPen(color(ink))
            painter.drawText(place, CENTER, card.tag)
            right = place.left() - 14

        left = art.right() + 16
        width = max(40, right - left)
        title, small = sized(base, 11, True), sized(base, 9.5)
        lines = [(card.title, title, "ink"), (card.sub, small, "bad" if card.tone == "bad" else "sub")]
        heights = [QFontMetrics(font).height() for _text, font, _ink in lines]
        bar = 0 if card.progress is None else 14
        y = rect.center().y() - (sum(heights) + 2 + bar) // 2
        for (text, font, ink), height in zip(lines, heights):
            painter.setFont(font)
            painter.setPen(color(ink))
            painter.drawText(QRect(left, y, width, height), LEFT, QFontMetrics(font).elidedText(text, Qt.TextElideMode.ElideRight, width))
            y += height + 2
        if card.progress is not None:
            track = QRectF(left, y + 4, width, 7)
            rounded(painter, track, 3, color("track"))
            if card.progress > 0:
                rounded(painter, QRectF(left, y + 4, max(7.0, width * min(1.0, card.progress)), 7), 3, color("fill"))

    def editorEvent(self, event: QEvent, _model: Any, option: QStyleOptionViewItem, index: QModelIndex) -> bool:
        kind = event.type()
        if kind not in (QEvent.Type.MouseMove, QEvent.Type.MouseButtonRelease):
            return False
        card = self.describe(index)
        if card is None:
            return False
        point = event.position().toPoint()
        hit = next((key for key, _text, place in self._buttons(self._card_rect(option), card, option.font) if place.contains(point)), "")
        if kind == QEvent.Type.MouseMove:
            if self._over != (index.row(), hit):
                # Only the card being left and the one being entered change.
                before, self._over = self._over[0], (index.row(), hit)
                for row in {before, index.row()}:
                    self.view.update(index.sibling(row, 0))
            return False
        if hit and event.button() == Qt.MouseButton.LeftButton:
            self.clicked.emit(index, hit)
            return True
        return False


class GridDelegate(CardDelegate):
    def sizeHint(self, _option: QStyleOptionViewItem, _index: QModelIndex) -> QSize:
        return self.view.gridSize()

    def draw(self, painter: QPainter, option: QStyleOptionViewItem, index: QModelIndex, card: Card) -> None:
        base, rect = option.font, option.rect.adjusted(1, 1, -13, -13)
        picked = bool(option.state & QStyle.StateFlag.State_Selected) and self.view.picks
        over = bool(option.state & QStyle.StateFlag.State_MouseOver)
        focus = bool(option.state & QStyle.StateFlag.State_HasFocus)
        rounded(painter, rect, 16, color("hover" if over else "card"), color("fill" if picked or over or focus else "line"),
                2 if picked or focus else 1)
        art = QRect(rect.left() + 10, rect.top() + 10, rect.width() - 20, self.view.art_height(rect.width() - 20))
        painter.setFont(base)
        self.draw_art(painter, art, card, 18)
        left, width = art.left() + 4, art.width() - 8
        title, small = sized(base, 10.5, True), sized(base, 9.5)
        y = art.bottom() + 9
        for text, font, ink in ((card.title, title, "ink"), (card.sub, small, "sub")):
            metrics = QFontMetrics(font)
            painter.setFont(font)
            painter.setPen(color(ink))
            painter.drawText(QRect(left, y, width, metrics.height()), LEFT, metrics.elidedText(text, Qt.TextElideMode.ElideRight, width))
            y += metrics.height() + 2
        font = sized(base, 9, True)
        metrics = QFontMetrics(font)
        painter.setFont(font)
        if card.badge:
            place = QRect(0, 0, metrics.horizontalAdvance(card.badge) + 14, metrics.height() + 6)
            place.moveBottomRight(art.bottomRight() - QRect(0, 0, 9, 9).bottomRight())
            rounded(painter, place, 7, QColor(NIGHT))
            painter.setPen(QColor("#FFFFFF"))
            painter.drawText(place, CENTER, card.badge)
        if self.view.picks:
            text = "Picked" if picked else "Pick"
            place = QRect(art.left() + 8, art.top() + 8, metrics.horizontalAdvance(text) + 20, metrics.height() + 8)
            rounded(painter, place, place.height() / 2, QColor("#3450E0" if picked else "#FFFFFF"))
            painter.setPen(QColor("#FFFFFF" if picked else NIGHT))
            painter.drawText(place, CENTER, text)


class CardList(QListWidget):
    """Rows, one under the other."""

    def __init__(self, describe: Callable[[QModelIndex], Card | None], images: Images) -> None:
        super().__init__()
        self.setObjectName("cards")
        self.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.setVerticalScrollMode(QAbstractItemView.ScrollMode.ScrollPerPixel)
        self.setMouseTracking(True)
        self.cards = RowDelegate(self, describe, images)
        self.setItemDelegate(self.cards)


class CardGrid(QListWidget):
    """Pictures side by side, as many as fit. With picks, a click picks one and another click lets it go."""

    def __init__(self, describe: Callable[[QModelIndex], Card | None], images: Images, least: int, ratio: float, picks: bool) -> None:
        super().__init__()
        self.picks, self.least, self.ratio = picks, least, ratio
        self.setObjectName("grid" if picks else "oneclick")
        self.setViewMode(QListView.ViewMode.IconMode)
        self.setResizeMode(QListView.ResizeMode.Adjust)
        self.setMovement(QListView.Movement.Static)
        self.setSelectionRectVisible(False)
        self.setSelectionMode(QAbstractItemView.SelectionMode.MultiSelection if picks else QAbstractItemView.SelectionMode.SingleSelection)
        self.setVerticalScrollMode(QAbstractItemView.ScrollMode.ScrollPerPixel)
        self.setVerticalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOn)       # so its coming and going can't change the columns
        self.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.setMouseTracking(True)
        self.setItemDelegate(GridDelegate(self, describe, images))
        self._fit()

    def art_height(self, width: int) -> int:
        return int(width * self.ratio)

    def _fit(self) -> None:
        room = max(self.least, self.viewport().width() - 2)
        width = room // max(1, room // self.least)
        text = QFontMetrics(sized(self.font(), 10.5, True)).height() + QFontMetrics(sized(self.font(), 9.5)).height()
        self.setGridSize(QSize(width, self.art_height(width - 34) + text + 47))

    def resizeEvent(self, event: Any) -> None:  # noqa: N802 - Qt's name
        self._fit()
        super().resizeEvent(event)
