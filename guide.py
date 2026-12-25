"""The Guide tab: short step-by-step guides to using the app."""
from __future__ import annotations

from dataclasses import dataclass
from html import escape

from PySide6.QtCore import Qt, Signal
from PySide6.QtWidgets import QHBoxLayout, QLabel, QListWidget, QPushButton, QTextBrowser, QVBoxLayout, QWidget

from theme import C


@dataclass(frozen=True)
class Guide:
    title: str
    steps: tuple[str, ...]
    tip: str = ""
    link: str = ""                              # a tab's name, or "Player"
    keys: tuple[tuple[str, str], ...] = ()


# Names of buttons and tabs are in **bold**; keep them the same as in the app itself.
GUIDES = (
    Guide("Download from a link", (
        "Copy the link of a video or song in your browser.",
        "Open **Downloads** and paste it into the big box. You can paste many at once, or drag links onto the window.",
        "Pick what to save beside **Save as**: **Video (MP4)** or one of the audio formats.",
        "Press **Start download**. Each link gets a card that shows its progress.",
    ), "You can keep pasting while downloads run. New links join in by themselves.", "Downloads"),
    Guide("Save music instead of video", (
        "Set **Save as** to an audio format before you start. MP3 plays everywhere.",
        "To change the quality, open **Settings** and set **Music quality**.",
        "Paste your links and press **Start download**.",
    ), "FLAC and WAV files are much larger, and sound no better than the site's own audio.", "Downloads"),
    Guide("Download a playlist or channel", (
        "Paste the playlist, channel or album link into the big box.",
        "Press **Start download**. Every video in it gets its own card.",
        "To take only some, open **Settings** and set **Videos per playlist** first.",
    ), "Spotify links work too. Spotify's own audio is protected, so each song is found on YouTube Music or SoundCloud.",
        "Downloads"),
    Guide("Save only a part", (
        "Paste a link in **Downloads** and click its card.",
        "Press **Only a part…** and type where to start and end, such as 1:30 and 2:15.",
        "Press **Use this part**, then **Start download**.",
    ), "To save the whole video after all, press **Only a part…** again and choose **Whole video**.", "Downloads"),
    Guide("Follow a channel or artist", (
        "Open **Following**, type a name and press **Find**. A channel or playlist link works too.",
        "Pick the right one and press **Follow**.",
        "New uploads show up under **New uploads**. Press **Play** on one, or **Download all**.",
        "Tick a channel to have its new uploads downloaded by themselves.",
    ), "The app looks every six hours while it is running, also from the system tray.", "Following"),
    Guide("Search without a link", (
        "Open **Search**, type what you want, pick a site and press **Search**.",
        "Click the results you want.",
        "Press **Download** to save them, or **Play** to stream them without saving.",
        "Pressing **Download** takes you to Downloads. Press **Start download** there.",
    ), link="Search"),
    Guide("Watch live TV", (
        "Open **Live TV** and choose to browse by **Country**, **Category** or **Language**, then pick one.",
        "Type in the box to find a channel by name, country or kind, such as news.",
        "Click a channel to watch it. It can take a few seconds to start.",
        "If it doesn't play, it may be off the air or closed to your country. Try another one.",
    ), "The channels are free ones collected by the iptv-org and Free-TV projects. The app doesn't run them.", "Live TV"),
    Guide("Play videos and music", (
        "Press **Play** on a finished card, or open the player from the side menu.",
        "Click the progress bar to jump, and double-click the picture for full screen.",
        "The queue on the right plays next. Drag to reorder it, and press **+** to add your own files.",
        "Turn on Autoplay, the radio button beside **UP NEXT**, to keep similar songs playing after the queue ends.",
    ), link="Player", keys=(
        ("Space", "Play or pause"), ("Left / Right", "Skip 5 seconds"), ("J / L", "Skip 10 seconds"),
        ("Up / Down", "Volume"), ("M", "Mute"), ("F", "Full screen"), ("N / P", "Next or previous"),
        ("[ / ]", "Slower or faster"), ("S", "Shuffle"), ("Q", "Show or hide the queue"), ("Y", "Show or hide lyrics"),
        ("R", "Karaoke"), ("E", "Key and equalizer"),
    )),
    Guide("Change the key and the sound", (
        "Press **Sound** in the player.",
        "Press **+** or **−** beside **Key** to raise or lower the song. Its speed stays the same.",
        "Pick a preset beside **Equalizer**, such as Full bass & treble, or drag the sliders yourself.",
        "The change is heard a few seconds later. The next song in the queue is prepared ahead.",
    ), "The equalizer stays on until you choose Flat. The key goes back to the original when you close the app.", "Player"),
    Guide("Fall asleep to music", (
        "Press **Sleep** in the player.",
        "Choose how long to keep playing, or **When this one ends**.",
        "The button shows the time left. Choose **Off** to cancel.",
    ), link="Player"),
    Guide("Sing karaoke", (
        "Play a song and press **Karaoke** in the player.",
        "The lyrics show in large text, and a few seconds later the singing is turned down.",
        "Sing the bright line. Click any line to jump to it.",
        "Drag **Singer** to keep a little of the voice as a guide.",
        "Press **Karaoke** again to bring the singer back.",
    ), "It works best on studio recordings. Backing singers and echo can stay, and live or mono recordings "
        "change little.", "Player"),
    Guide("See and edit lyrics", (
        "Play a song and press **Lyrics** in the player.",
        "Click a timed line to play from it.",
        "If the words are missing or wrong, press **Edit** and type or paste them, one line at a time.",
        "To time them, press **Tap along**, then press Space as each line starts.",
        "Save. To go back to the lyrics found online, save with no text.",
    ), link="Player"),
    Guide("Find what you saved", (
        "Open **History** and press **Show in folder**.",
        "**History** lists everything you have saved, day by day. Press **Play** to play it.",
        "To save somewhere else, open **Settings** and change **Save to**.",
    ), "To keep downloads out of History, tick **Incognito** in Settings.", "History"),
    Guide("Get subtitles", (
        "Open **Settings** and find **Subtitles**.",
        "Choose **Embed in the video** or **Save as .srt file**.",
        "Type the **Languages** you want, such as en, es, or type all.",
    ), "If a video has no subtitles, you still get the video.", "Settings"),
    Guide("When a download fails", (
        "Read the reason on the card, then press **Try again**. The one above the list does all of them.",
        "If it fails again, open **Settings** and press **Update yt-dlp now**. Sites change often, and this keeps up with them.",
        "If many fail at once, the site is slowing you down. Raise **Pause between requests** or lower **Downloads at once** in Settings.",
        "If audio formats fail, press **Download** under **FFmpeg** in Settings.",
        "If the player shows a black picture, press **Convert to H.264** when it offers.",
    ), "Private videos, and ones that need an account, can't be downloaded.", "Settings"),
    Guide("Close the app fully", (
        "Closing the window keeps the app in the system tray, by the clock, so downloads carry on.",
        "Click its icon there to bring the window back.",
        "Right-click the icon and choose **Exit** to close it fully.",
    )),
)


def _bold(text: str) -> str:
    return "".join(f"<b>{part}</b>" if i % 2 else part
                   for i, part in enumerate(escape(text).split("**")))


def guide_html(guide: Guide) -> str:
    accent, muted = C["fill"], C["sub"]
    parts = [f'<h2 style="margin:0 0 14px 0">{escape(guide.title)}</h2>', '<table cellspacing="0" style="margin-top:12px">']
    parts += [f'<tr><td style="color:{accent}; font-weight:600; padding:0 16px 12px 0">{number}</td>'
              f'<td style="padding-bottom:12px">{_bold(step)}</td></tr>' for number, step in enumerate(guide.steps, 1)]
    parts.append("</table>")
    if guide.tip:
        parts.append(f'<p style="color:{muted}; margin:4px 0 0 0">{_bold(guide.tip)}</p>')
    if guide.keys:
        parts.append('<h3 style="margin:12px 0 8px 0">Keyboard</h3><table cellspacing="0" style="margin-top:8px">')
        parts += [f'<tr><td style="padding:0 28px 6px 0"><b>{escape(key)}</b></td>'
                  f'<td style="padding-bottom:6px">{escape(does)}</td></tr>' for key, does in guide.keys]
        parts.append("</table>")
    return "".join(parts)


class GuidePage(QWidget):
    """Topics on the left, the chosen guide on the right."""

    open_requested = Signal(str)                # the guide's link

    def __init__(self) -> None:
        super().__init__()
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.setSpacing(12)
        words = QVBoxLayout()
        words.setSpacing(0)
        for text, name in (("Guide", "title"), ("Short steps for everything the app can do.", "muted")):
            label = QLabel(text)
            label.setObjectName(name)
            words.addWidget(label)
        outer.addLayout(words)
        layout = QHBoxLayout()
        layout.setSpacing(16)
        outer.addLayout(layout, 1)
        self.topics = QListWidget()
        self.topics.setObjectName("topics")
        self.topics.setAccessibleName("Guides")
        self.topics.setFixedWidth(260)
        self.topics.addItems([guide.title for guide in GUIDES])
        layout.addWidget(self.topics)

        right = QVBoxLayout()
        right.setSpacing(10)
        self.text = QTextBrowser()
        self.text.setObjectName("guide")
        right.addWidget(self.text, 1)
        self.open_btn = QPushButton()
        self.open_btn.clicked.connect(lambda: self.open_requested.emit(GUIDES[self.topics.currentRow()].link))
        right.addWidget(self.open_btn, 0, Qt.AlignmentFlag.AlignLeft)
        layout.addLayout(right, 1)

        self.topics.currentRowChanged.connect(self._show)
        self.topics.setCurrentRow(0)

    def refresh(self) -> None:
        """Again in the colours now in use."""
        self._show(self.topics.currentRow())

    def _show(self, row: int) -> None:
        guide = GUIDES[row]
        self.text.setHtml(guide_html(guide))
        self.open_btn.setVisible(bool(guide.link))
        self.open_btn.setText(f"Open {guide.link}")
