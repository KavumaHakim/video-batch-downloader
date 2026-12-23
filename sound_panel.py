"""The player's key and equalizer: the panel that sets them, and the FFmpeg filters that make them."""

from __future__ import annotations

import cmath
import math

from PySide6.QtCore import QPoint, Qt, Signal
from PySide6.QtWidgets import QComboBox, QFrame, QGridLayout, QHBoxLayout, QLabel, QSlider, QToolButton, QVBoxLayout, QWidget

# The same bands and presets as the Android app's Equalizer.kt.
BANDS = (60, 230, 910, 3600, 14000)
MAX_DB = 12
MAX_KEY = 6
FLAT = (0, 0, 0, 0, 0)
PRESETS = {
    "Flat": FLAT, "Bass boost": (7, 4, 0, 0, 0), "Treble boost": (0, 0, 0, 4, 6),
    "Full bass & treble": (10, 5, 0, 5, 10), "Vocal": (-3, 0, 4, 4, 0),
    "Rock": (5, 2, -2, 2, 4), "Dance": (6, 3, 0, 2, 3), "Acoustic": (3, 2, 1, 2, 2), "Night": (-4, 0, 2, 2, -3),
}
CUSTOM = "Custom"


def parse_gains(text: str) -> tuple[int, ...]:
    """The saved "7,4,0,0,0" as decibels; flat when it is anything else."""
    try:
        gains = tuple(max(-MAX_DB, min(MAX_DB, int(part))) for part in text.split(","))
    except ValueError:
        return FLAT
    return gains if len(gains) == len(BANDS) else FLAT


def loudest_boost(gains: tuple[int, ...]) -> float:
    """The most any pitch is raised, in decibels. Neighbouring bands overlap, so it can be above the highest gain."""
    def boost(hz: float) -> float:
        z = cmath.exp(-2j * math.pi * hz / 44100)
        total = 0.0
        for band, gain in zip(BANDS, gains):
            a, w = 10 ** (gain / 40), 2 * math.pi * band / 44100
            alpha = math.sin(w) / (2 * 0.9)
            middle = -2 * math.cos(w) * z
            total += 20 * math.log10(abs((1 + alpha * a + middle + (1 - alpha * a) * z * z)
                                         / (1 + alpha / a + middle + (1 - alpha / a) * z * z)))
        return total

    return max(0.0, *(boost(20 * 1000 ** (step / 60)) for step in range(61)))      # 20 Hz to 20 kHz


def sound_filter(key: int, gains: tuple[int, ...]) -> str:
    """FFmpeg filters for a key change in semitones and the equalizer; "" when neither changes anything."""
    filters = []
    if any(gains):
        if (boost := loudest_boost(gains)) > 0:
            filters.append(f"volume=-{boost:.1f}dB")        # room for it, so loud parts don't distort
        filters += [f"equalizer=f={hz}:t=q:w=0.9:g={gain}" for hz, gain in zip(BANDS, gains) if gain]
    if key:
        ratio = 2 ** (key / 12)
        # Played faster it sounds higher; atempo then gives it its length back.
        filters.append(f"aresample=44100,asetrate={round(44100 * ratio)},aresample=44100,atempo={1 / ratio:.6f}")
    return ",".join(filters)


class SoundPanel(QFrame):
    """Opens over the player's Sound button."""

    changed = Signal()

    def __init__(self, parent: QWidget, gains: tuple[int, ...]) -> None:
        super().__init__(parent, Qt.WindowType.Popup)
        self.setObjectName("soundPanel")
        self.key = 0
        layout = QVBoxLayout(self)
        layout.setContentsMargins(16, 14, 16, 14)
        layout.setSpacing(12)

        row = QHBoxLayout()
        row.addWidget(QLabel("Key"))
        row.addStretch(1)
        self.lower = self._step("−", "Lower the key", -1)
        self.key_label = QLabel()
        self.key_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.key_label.setMinimumWidth(70)
        self.higher = self._step("+", "Raise the key", 1)
        for widget in (self.lower, self.key_label, self.higher):
            row.addWidget(widget)
        layout.addLayout(row)

        row = QHBoxLayout()
        row.addWidget(QLabel("Equalizer"))
        row.addStretch(1)
        self.preset = QComboBox()
        self.preset.setAccessibleName("Equalizer preset")
        self.preset.addItems([*PRESETS, CUSTOM])
        self.preset.textActivated.connect(self._use_preset)
        row.addWidget(self.preset)
        layout.addLayout(row)

        grid = QGridLayout()
        grid.setHorizontalSpacing(14)
        self.sliders: list[QSlider] = []
        self.values: list[QLabel] = []
        for column, hz in enumerate(BANDS):
            name = f"{hz // 1000}k" if hz % 1000 == 0 else f"{hz / 1000:.1f}k" if hz > 1000 else str(hz)
            slider = QSlider(Qt.Orientation.Vertical)
            slider.setRange(-MAX_DB, MAX_DB)
            slider.setFixedHeight(120)
            slider.setAccessibleName(f"{name} hertz")
            slider.valueChanged.connect(self._moved)
            value = QLabel()
            value.setMinimumWidth(28)
            for row_index, widget in enumerate((value, slider, QLabel(name))):
                grid.addWidget(widget, row_index, column, Qt.AlignmentFlag.AlignHCenter)
            self.sliders.append(slider)
            self.values.append(value)
        layout.addLayout(grid)
        self._show_gains(gains)
        self._show_key()

    @property
    def gains(self) -> tuple[int, ...]:
        return tuple(slider.value() for slider in self.sliders)

    def open_over(self, button: QWidget) -> None:
        self.adjustSize()
        corner = button.mapToGlobal(QPoint(button.width() - self.width(), -self.height() - 8))
        area = button.screen().availableGeometry()
        self.move(max(area.left(), corner.x()), max(area.top(), corner.y()))
        self.show()

    def _step(self, text: str, tip: str, by: int) -> QToolButton:
        button = QToolButton()
        button.setText(text)
        button.setToolTip(tip)
        button.setAccessibleName(tip)
        button.clicked.connect(lambda: self.set_key(self.key + by))
        return button

    def set_key(self, key: int) -> None:
        self.key = max(-MAX_KEY, min(MAX_KEY, key))
        self._show_key()
        self.changed.emit()

    def _show_key(self) -> None:
        self.key_label.setText(f"{self.key:+d}" if self.key else "Original")
        self.lower.setEnabled(self.key > -MAX_KEY)
        self.higher.setEnabled(self.key < MAX_KEY)

    def _use_preset(self, name: str) -> None:
        if name in PRESETS:
            self._show_gains(PRESETS[name])
            self.changed.emit()

    def _show_gains(self, gains: tuple[int, ...]) -> None:
        for slider, gain in zip(self.sliders, gains):
            slider.blockSignals(True)
            slider.setValue(gain)
            slider.blockSignals(False)
        self._show_values()

    def _moved(self) -> None:
        self._show_values()
        self.changed.emit()

    def _show_values(self) -> None:
        for label, gain in zip(self.values, self.gains):
            label.setText(f"{gain:+d}" if gain else "0")
            label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.preset.setCurrentText(next((name for name, gains in PRESETS.items() if gains == self.gains), CUSTOM))
