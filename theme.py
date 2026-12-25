"""The app's colours, in light and dark, and the style sheet made from them."""

from __future__ import annotations

from pathlib import Path
from string import Template

from PySide6.QtCore import QSize, Qt
from PySide6.QtGui import QColor, QFont, QFontDatabase, QGuiApplication, QIcon, QPainter, QPalette, QPixmap
from PySide6.QtWidgets import QApplication, QLabel

THEMES = (("Light", "light"), ("Dark", "dark"), ("Same as Windows", "system"))

LIGHT = {
    "bg": "#F2F6FD", "card": "#FFFFFF", "hover": "#F6F9FF", "ink": "#14213D", "sub": "#52607A", "dim": "#8A96AD",
    "line": "#D6E0F0", "blue": "#3450E0", "bluehover": "#2A43C4", "fill": "#3450E0", "soft": "#E1E9FD", "softink": "#2439B0",
    "track": "#E1E9F6", "ok": "#0C6B45", "okbg": "#D6F4E5", "warn": "#7A4B00", "warnbg": "#FFEFC2",
    "bad": "#A62C1A", "badbg": "#FDE5DF",
}
DARK = {
    "bg": "#101729", "card": "#1A2440", "hover": "#202C4D", "ink": "#F2F5FD", "sub": "#A9B5D0", "dim": "#6C7999",
    "line": "#2F3C60", "blue": "#3F5BEA", "bluehover": "#5570F2", "fill": "#9DB0FF", "soft": "#2A3869", "softink": "#D3DCFF",
    "track": "#2F3C60", "ok": "#7BE5B2", "okbg": "#17402F", "warn": "#FFD27A", "warnbg": "#473512",
    "bad": "#FFAE9E", "badbg": "#4A211C",
}
NIGHT = "#14213D"      # the ink on yellow, in either theme
# Behind a letter where there is no picture: (tile, ink).
TILES = (("#FFC83D", NIGHT), ("#3450E0", "#FFFFFF"), ("#BFE8D2", "#0C4A31"), ("#FF8A5B", NIGHT), ("#A9D4FF", NIGHT), ("#3B2F7A", "#FFFFFF"))

C = dict(LIGHT)                 # the colours in use

# Segoe Fluent Icons (Windows 11) and Segoe MDL2 Assets (Windows 10) share their code points.
ICON_FONTS = ("Segoe Fluent Icons", "Segoe MDL2 Assets")


def color(name: str) -> QColor:
    return QColor(C[name])


def tone(label: QLabel, name: str = "") -> None:
    """Colour a line of text by what it says: "ok", "warn", "bad", or plain."""
    label.setProperty("tone", name)
    label.style().unpolish(label)
    label.style().polish(label)


def icon_font() -> str:
    families = set(QFontDatabase.families())
    return next((name for name in ICON_FONTS if name in families), "")


def glyph_icon(glyph: str, ink: str, on: str) -> QIcon:
    """An icon from Windows' own icon font, in one colour, and another when its button is chosen."""
    icon, family = QIcon(), icon_font()
    if not family:
        return icon
    for shade, state in ((ink, QIcon.State.Off), (on, QIcon.State.On)):
        pixmap = QPixmap(QSize(40, 40))
        pixmap.fill(Qt.GlobalColor.transparent)
        painter = QPainter(pixmap)
        font = QFont(family)
        font.setPixelSize(34)
        painter.setFont(font)
        painter.setPen(QColor(shade))
        painter.drawText(pixmap.rect(), Qt.AlignmentFlag.AlignCenter, glyph)
        painter.end()
        icon.addPixmap(pixmap, QIcon.Mode.Normal, state)
    return icon


STYLE = """
QWidget { color: $ink; font-family: "Segoe UI Variable Text", "Segoe UI", "Inter", sans-serif; font-size: 10.5pt; }
QMainWindow, QMessageBox, QDialog { background: $bg; }
QLabel, QCheckBox, QRadioButton { background: transparent; }
QLabel#title { font-family: "Segoe UI Variable Display", "Segoe UI", sans-serif; font-size: 24pt; font-weight: 700; }
QLabel#heading { font-family: "Segoe UI Variable Display", "Segoe UI", sans-serif; font-size: 14pt; font-weight: 700; }
QLabel#muted { color: $sub; }
QLabel#badge { background: #FFC83D; color: #14213D; border-radius: 9px; padding: 1px 7px; font-size: 9pt; font-weight: 700; }
QLabel[tone="ok"] { color: $ok; }
QLabel[tone="warn"] { color: $warn; }
QLabel[tone="bad"] { color: $bad; }

QFrame#side { background: $card; border: none; border-right: 1px solid $line; }
QLabel#brand { font-weight: 700; font-size: 10.5pt; }
QPushButton#nav { background: transparent; border: none; border-radius: 12px; padding: 0 12px; min-height: 42px; text-align: left; font-weight: 600; }
QPushButton#nav:hover { background: $bg; }
QPushButton#nav:checked { background: $soft; color: $softink; }
QPushButton#nav:focus { border: 2px solid $fill; }
QPushButton#now { background: $bg; border: 1px solid $line; border-radius: 14px; padding: 9px 12px; text-align: left; font-weight: 600; font-size: 9.5pt; }
QPushButton#now:hover { background: $soft; }

QTabWidget::pane { border: none; background: transparent; }

QFrame#hero { background: $blue; border: none; border-radius: 20px; }
QFrame#hero QLabel { color: #FFFFFF; font-weight: 600; }
QFrame#hero QLabel#heading { font-size: 13.5pt; }
QFrame#hero QLabel#light { font-weight: 400; }
QFrame#hero QPlainTextEdit, QFrame#hero QLineEdit, QFrame#hero QComboBox { background: #FFFFFF; color: #14213D; border: 2px solid #FFFFFF; }
QFrame#hero QPlainTextEdit:focus, QFrame#hero QLineEdit:focus, QFrame#hero QComboBox:focus { border-color: #FFC83D; }
QFrame#hero QPushButton#ghost { background: transparent; color: #FFFFFF; border: 1px solid #A9B7FF; }
QFrame#hero QPushButton#ghost:hover, QFrame#hero QPushButton#ghost:checked { background: $bluehover; border-color: #FFFFFF; }

QFrame#card { background: $card; border: 1px solid $line; border-radius: 16px; }

QLineEdit, QPlainTextEdit, QComboBox, QSpinBox, QDoubleSpinBox { background: $card; color: $ink; border: 1px solid $line; border-radius: 11px; padding: 0 12px; min-height: 38px; selection-background-color: #3450E0; selection-color: #FFFFFF; }
QPlainTextEdit { padding: 6px 8px; }
QLineEdit:hover, QPlainTextEdit:hover, QComboBox:hover, QSpinBox:hover, QDoubleSpinBox:hover { border-color: $dim; }
QLineEdit:focus, QPlainTextEdit:focus, QComboBox:focus, QSpinBox:focus, QDoubleSpinBox:focus { border-color: $fill; }
QLineEdit:disabled, QComboBox:disabled, QSpinBox:disabled, QDoubleSpinBox:disabled { color: $dim; background: $bg; }
QComboBox::drop-down { border: none; width: 28px; subcontrol-origin: padding; subcontrol-position: center right; }
QComboBox::down-arrow { image: url(@ui/arrow_down.png); width: 12px; height: 8px; margin-right: 8px; }
QComboBox::down-arrow:disabled { image: url(@ui/arrow_down_dim.png); }
QComboBox QAbstractItemView { background: $card; color: $ink; border: 1px solid $line; padding: 4px; selection-background-color: $soft; selection-color: $softink; outline: none; }
QSpinBox, QDoubleSpinBox { padding-right: 26px; }
QSpinBox::up-button, QSpinBox::down-button, QDoubleSpinBox::up-button, QDoubleSpinBox::down-button { subcontrol-origin: border; width: 24px; border: none; background: transparent; border-radius: 4px; }
QSpinBox::up-button, QDoubleSpinBox::up-button { subcontrol-position: top right; margin: 4px 4px 0 0; }
QSpinBox::down-button, QDoubleSpinBox::down-button { subcontrol-position: bottom right; margin: 0 4px 4px 0; }
QSpinBox::up-button:hover, QSpinBox::down-button:hover, QDoubleSpinBox::up-button:hover, QDoubleSpinBox::down-button:hover { background: $track; }
QSpinBox::up-arrow, QDoubleSpinBox::up-arrow { image: url(@ui/arrow_up.png); width: 12px; height: 8px; }
QSpinBox::down-arrow, QDoubleSpinBox::down-arrow { image: url(@ui/arrow_down.png); width: 12px; height: 8px; }
QSpinBox::up-arrow:disabled, QSpinBox::up-arrow:off, QDoubleSpinBox::up-arrow:off { image: url(@ui/arrow_up_dim.png); }
QSpinBox::down-arrow:disabled, QSpinBox::down-arrow:off, QDoubleSpinBox::down-arrow:off { image: url(@ui/arrow_down_dim.png); }

QPushButton { background: $card; color: $ink; border: 1px solid $line; border-radius: 11px; padding: 0 16px; min-height: 38px; font-weight: 600; }
QPushButton:hover { background: $soft; border-color: $dim; }
QPushButton:pressed { background: $track; }
QPushButton:focus { border-color: $fill; }
QPushButton:disabled { color: $dim; background: $bg; border-color: $line; }
QPushButton#primary { background: #FFC83D; border: 2px solid #FFC83D; color: #14213D; font-weight: 700; padding: 0 22px; }
QPushButton#primary:hover { background: #FFD566; border-color: #FFD566; }
QPushButton#primary:pressed { background: #F2B71F; }
QPushButton#primary:focus { border-color: $ink; }
QPushButton#primary:disabled { background: $track; border-color: $track; color: $dim; }
QPushButton#chip { background: $card; border: 1px solid $line; border-radius: 19px; min-height: 36px; padding: 0 16px; }
QPushButton#chip:hover { background: $soft; }
QPushButton#chip:checked { background: $ink; border-color: $ink; color: $card; }
QPushButton#chip:focus { border-color: $fill; }

QListWidget { background: transparent; border: none; outline: none; }
QListWidget#cards::item, QListWidget#grid::item { border: none; background: transparent; }
QListWidget#cards::item:selected, QListWidget#grid::item:selected { background: transparent; }
QListWidget#oneclick { activate-on-singleclick: 1; }
QListWidget#topics { background: $card; border: 1px solid $line; border-radius: 16px; padding: 8px; }
QListWidget#topics::item { padding: 10px 12px; border-radius: 10px; }
QListWidget#topics::item:hover { background: $bg; }
QListWidget#topics::item:selected { background: $soft; color: $softink; }
QTextBrowser#guide { background: $card; border: 1px solid $line; border-radius: 16px; padding: 18px; }
QListWidget#plain { background: $card; border: 1px solid $line; border-radius: 16px; padding: 8px; }
QListWidget#plain::item { padding: 9px 10px; border-radius: 10px; color: $ink; }
QListWidget#plain::item:hover { background: $bg; }
QListWidget#plain::item:selected { background: $soft; color: $softink; }

QProgressBar { background: $track; border: none; border-radius: 3px; text-align: center; }
QProgressBar::chunk { background: $fill; border-radius: 3px; }

QCheckBox { spacing: 10px; min-height: 30px; }
QCheckBox::indicator, QListWidget::indicator { width: 20px; height: 20px; border: 1px solid $dim; border-radius: 6px; background: $card; }
QCheckBox::indicator:hover, QListWidget::indicator:hover { border-color: $fill; }
QCheckBox::indicator:focus { border: 2px solid $fill; }
QCheckBox::indicator:checked, QListWidget::indicator:checked { background: #3450E0; border-color: #3450E0; image: url(@ui/check.png); }
QCheckBox::indicator:disabled { background: $track; border-color: $line; }
QCheckBox:disabled { color: $dim; }

QScrollArea { background: transparent; border: none; }
QScrollBar:vertical { background: transparent; width: 12px; margin: 2px; }
QScrollBar::handle:vertical { background: $line; border-radius: 4px; min-height: 32px; }
QScrollBar::handle:vertical:hover { background: $dim; }
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical, QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical { background: transparent; height: 0; }
QScrollBar:horizontal { background: transparent; height: 12px; margin: 2px; }
QScrollBar::handle:horizontal { background: $line; border-radius: 4px; min-width: 32px; }
QScrollBar::add-line:horizontal, QScrollBar::sub-line:horizontal, QScrollBar::add-page:horizontal, QScrollBar::sub-page:horizontal { background: transparent; width: 0; }

QMenu { background: $card; color: $ink; border: 1px solid $line; padding: 6px; }
QMenu::item { padding: 8px 24px; border-radius: 8px; }
QMenu::item:selected { background: $soft; color: $softink; }
QMenu::separator { height: 1px; background: $line; margin: 4px 8px; }
QToolTip { background: $card; color: $ink; border: 1px solid $line; padding: 5px 8px; }
"""


def fill(style: str) -> str:
    return Template(style).substitute(C)


def apply(app: QApplication, mode: str, ui_assets: Path) -> None:
    """Use a theme: "light", "dark", or "system" for the one Windows is set to."""
    hints = QGuiApplication.styleHints()
    if hasattr(hints, "setColorScheme"):        # Qt 6.8: also gives the title bar its colour
        hints.setColorScheme({"dark": Qt.ColorScheme.Dark, "system": Qt.ColorScheme.Unknown}.get(mode, Qt.ColorScheme.Light))
    dark = mode == "dark" or (mode == "system" and hints.colorScheme() == Qt.ColorScheme.Dark)
    C.update(DARK if dark else LIGHT)
    if app.style().objectName() != "fusion":
        app.setStyle("Fusion")
    base = QFont()
    base.setFamilies(["Segoe UI Variable Text", "Segoe UI", "Inter", "Noto Sans", "sans-serif"])
    base.setPointSizeF(10.5)
    base.setHintingPreference(QFont.HintingPreference.PreferFullHinting)
    app.setFont(base)
    role, palette = QPalette.ColorRole, QPalette()
    for name, roles in {"bg": (role.Window,), "card": (role.Base, role.Button, role.ToolTipBase), "hover": (role.AlternateBase,),
                        "ink": (role.WindowText, role.Text, role.ButtonText, role.ToolTipText), "blue": (role.Highlight,),
                        "sub": (role.PlaceholderText,), "softink": (role.Link,)}.items():
        for each in roles:
            palette.setColor(each, color(name))
    palette.setColor(role.HighlightedText, QColor("#FFFFFF"))
    for each in (role.Text, role.WindowText, role.ButtonText):
        palette.setColor(QPalette.ColorGroup.Disabled, each, color("dim"))
    app.setPalette(palette)
    style = fill(STYLE).replace("@ui", ui_assets.as_posix())
    if app.styleSheet() != style:               # styling every widget again takes a while
        app.setStyleSheet(style)
