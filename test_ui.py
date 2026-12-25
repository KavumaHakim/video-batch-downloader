"""Checks the cards, the side menu and the themes. Run: python -m unittest test_ui"""

import datetime
import json
import os
import re
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtCore import Qt
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication, QStyleOptionViewItem

import app
import theme
import tv
from downloader import DownloadJob
from search import SearchResult

LINK = "https://www.youtube.com/watch?v=aaaaaaaaaa"


class UiTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.app = QApplication.instance() or QApplication([])

    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(folder.cleanup)
        self.dir = Path(folder.name)
        self.song = self.dir / "song.mp3"
        self.song.write_bytes(b"x")
        for name in ("SETTINGS_FILE", "FOLLOWS_FILE", "HISTORY_FILE", "LOG_FILE"):
            self.patch(app, name, self.dir / Path(getattr(app, name)).name)
        self.patch(app.MainWindow, "_startup_update_checks", lambda _self: None)
        self.patch(app.MainWindow, "_build_tray", lambda _self: None)
        self.patch(tv, "fetch", lambda _path: [])

    def patch(self, *args) -> None:
        patcher = patch.object(*args)
        patcher.start()
        self.addCleanup(patcher.stop)

    def window(self) -> app.MainWindow:
        window = app.MainWindow()
        self.addCleanup(window.deleteLater)
        self.addCleanup(window._shutdown)
        window.show()
        window.resize(1000, 760)
        self.app.processEvents()
        return window

    def press(self, cards, row: int, key: str) -> None:
        """Click a button painted on a card."""
        delegate, index = cards.cards, cards.model().index(row, 0)
        option = QStyleOptionViewItem()
        cards.initViewItemOption(option)
        option.rect = cards.visualRect(index)
        place = next(p for k, _t, p in delegate._buttons(delegate._card_rect(option), delegate.describe(index), option.font) if k == key)
        QTest.mouseClick(cards.viewport(), Qt.MouseButton.LeftButton, pos=place.center())

    def test_side_menu(self) -> None:
        window = self.window()
        self.assertIs(window.focusWidget(), window.direct_edit, "ready for a paste")
        for name, button in window.nav.items():
            QTest.mouseClick(button, Qt.MouseButton.LeftButton)
            self.assertEqual(window.tabs.tabText(window.tabs.currentIndex()), name)
        window._open_place("Search")            # from a guide's button
        self.assertTrue(window.nav["Search"].isChecked())
        for guide in app.GuidePage.__init__.__globals__["GUIDES"]:
            self.assertTrue(not guide.link or guide.link == "Player" or guide.link in window.nav, guide.link)

    def test_download_cards(self) -> None:
        window = self.window()
        for number, status in enumerate(("Completed", "Failed", "Downloading", "Queued"), 1):
            window.jobs.append(DownloadJob(number, LINK + str(number), title=status, status=status))
        window.jobs[0].output_path = str(self.song)
        window._render_jobs()
        done = []
        self.patch(window, "_play_jobs", lambda jobs: done.append(("play", jobs[0].title)))
        self.patch(window, "_retry_jobs", lambda jobs: done.append(("retry", jobs[0].title)))
        self.press(window.jobs_list, 0, "Play")
        self.press(window.jobs_list, 1, "Retry")
        self.assertEqual(done, [("play", "Completed"), ("retry", "Failed")])
        self.assertEqual(window.summary_label.text(), "1 saved, 1 on the way, 1 in line, 1 needs a look")
        window._set_filter("Failed")
        self.assertEqual(window.jobs_list.count(), 1)
        self.assertTrue(window.retry_btn.isVisible())
        window.jobs[1].status = "Queued"
        window._render_jobs()
        self.assertFalse(window.retry_btn.isVisible(), "nothing left to try again")

    def test_picking_results(self) -> None:
        window = self.window()
        window._open_place("Search")
        window.search_results = [SearchResult(f"Song {n}", LINK + str(n), "YouTube") for n in range(3)]
        window._render_search_results()
        self.app.processEvents()
        grid = window.search_grid
        for row in (0, 2, 0):                   # the second click lets it go
            QTest.mouseClick(grid.viewport(), Qt.MouseButton.LeftButton, pos=grid.visualItemRect(grid.item(row)).center())
        self.assertEqual([r.title for r in window._picked_results()], ["Song 2"])
        self.assertEqual(window.add_selected_btn.text(), "Download 1")
        window.pick_btn.click()
        window.add_selected_btn.click()
        self.assertEqual(len(window.jobs), 3)
        self.assertTrue(window.nav["Downloads"].isChecked())

    def test_history(self) -> None:
        now = datetime.datetime.now()
        day = datetime.timedelta(days=1)
        app.HISTORY_FILE.write_text(json.dumps([
            {"timestamp": (now - day).isoformat(), "title": "Old", "status": "Failed", "url": LINK + "1", "error": "Private"},
            {"timestamp": now.isoformat(), "title": "New", "status": "Completed", "url": LINK + "2", "output_path": str(self.song)}]))
        window = self.window()
        window._open_place("History")
        self.app.processEvents()
        self.assertEqual([window.history_list.item(row).text() for row in range(4)], ["Today", "New", "Yesterday", "Old"])
        played = []
        self.patch(window, "play", lambda items, replace=False: played.append(items[0].path))
        self.press(window.history_list, 1, "play")
        self.assertEqual(played, [str(self.song)])

    def test_theme_is_kept(self) -> None:
        window = self.window()
        self.assertEqual(theme.C["bg"], theme.LIGHT["bg"])
        window.theme_box.setCurrentIndex(window.theme_box.findData("dark"))
        self.assertEqual(theme.C["bg"], theme.DARK["bg"])
        self.assertIn(theme.DARK["bg"], self.app.styleSheet())
        self.assertEqual(json.loads(app.SETTINGS_FILE.read_text())["theme"], "dark")
        self.addCleanup(theme.apply, self.app, "light", app.UI_ASSETS)
        self.assertEqual(self.window().theme_box.currentData(), "dark")

    def test_text_can_be_read(self) -> None:
        def light(colour: str) -> float:
            parts = [int(colour[n:n + 2], 16) / 255 for n in (1, 3, 5)]
            r, g, b = (p / 12.92 if p <= 0.03928 else ((p + 0.055) / 1.055) ** 2.4 for p in parts)
            return 0.2126 * r + 0.7152 * g + 0.0722 * b

        for name, colours in (("light", theme.LIGHT), ("dark", theme.DARK)):
            self.assertEqual(colours.keys(), theme.LIGHT.keys())
            pairs = [(ink, ground) for ink in ("ink", "sub", "ok", "warn", "bad") for ground in ("bg", "card", "hover")]
            pairs += [("softink", "soft"), ("ok", "okbg"), ("warn", "warnbg"), ("bad", "badbg"), ("card", "ink"), ("ink", "soft")]
            for ink, ground in pairs:
                a, b = sorted((light(colours[ink]), light(colours[ground])), reverse=True)
                self.assertGreaterEqual((a + 0.05) / (b + 0.05), 4.5, f"{name}: {ink} on {ground}")
        self.assertFalse(re.findall(r"\$\w+", theme.fill(theme.STYLE)))


if __name__ == "__main__":
    unittest.main()
