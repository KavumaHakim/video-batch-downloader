# Video Batch Downloader

A Windows app for downloading a lot of videos at once. Paste links, press
**Start download**, and watch them come down one card at a time. It handles
playlists, whole channels, Instagram posts with several clips, and Spotify
links, and it can save audio instead of video.

---

## Installing

Grab the latest from the [releases page](https://github.com/KavumaHakim/video-batch-downloader/releases).
Two downloads, same app:

| Download | Pick this if |
|---|---|
| **VideoBatchDownloader-&lt;version&gt;-setup.exe** | You want it installed properly — Start Menu entry, optional desktop icon, an uninstaller, and FFmpeg already included so everything works offline. |
| **VideoBatchDownloader.exe** | You want it portable — one file, no install, runs from a USB stick. It fetches FFmpeg itself the first time it needs it. |

The installer needs no administrator rights. It installs to your own user
folder, upgrades an older version in place, and keeps your settings, history
and log. Uninstalling removes those too, along with what you follow and your
lyrics; your downloads stay.

Windows may warn that the app is from an unknown publisher, because the build
is not code-signed. Choose **More info → Run anyway** if you are happy to.

There is also an **Android version**: see [android/README.md](android/README.md).

---

The **Guide** tab in the app has short step-by-step guides to everything below.

The app looks for a new version when it starts and twice a day while it runs,
also from the system tray. When one is out, it tells you and shows an
**Update** button at the top of the window.

---

## Downloading something

1. Open the **Downloads** tab.
2. Paste one or more links into **Add links**. Separate them with new lines,
   commas or spaces — any mixture works. You can also drag links straight from
   your browser onto the window.
3. Press **Start download**.

That is the whole thing. Files land in your output folder, which starts as
`Video Batch Downloader` inside your Videos folder and can be changed in
Settings. Each name ends with the video's id, as in `My song [dQw4w9WgXcQ].mp3`,
so two videos with the same title are both kept. Very long titles are shortened.

### What you can paste

| Paste this | You get |
|---|---|
| A video link | That video. |
| A playlist, channel or album link | Every video behind it, each queued separately. |
| An Instagram post with several photos or clips | All of its items, as separate files. |
| A Spotify track, album or playlist link | Each track, found on YouTube Music or SoundCloud. Spotify shares only the first 100 of a playlist. |
| A `.txt` file of links | Everything in it — use **From a file**, or drop the file on the window. |

Anything that is not a usable link stays in the list marked `Invalid` and is
skipped rather than stopping the batch.

---

## The download list

Each download is a card showing its artwork, title, where it came from, how it
is going, and a progress bar. The coloured edge and the label on the right tell
you its state at a glance.

| State | Means |
|---|---|
| **Queued** | Waiting its turn. |
| **Downloading** | In progress — the card shows size, speed and time left. |
| **Waiting** | Holding off because the site is rate limiting. It will carry on by itself. |
| **Completed** | Done. |
| **Skipped** | That video was already in your output folder, in the format you chose. |
| **Failed** | Something went wrong — the reason is on the card. |

**Things you can do to a card**

- The button on the right changes with the state: **Retry** a failed download,
  **Play** a finished video or song in the built-in player, or **Open** the
  folder of anything else that finished (photos, for instance).
- **Double-click** a card to play it, or the original page if it has not
  downloaded yet.
- **Right-click** for everything else: play it or add it to the player queue,
  stream it without downloading, open the folder or the source page, copy the
  link or the error, retry, or remove it from the queue. Select several cards
  first and it applies to all of them.

**Above the list**, the **All / Active / Done / Failed** buttons filter what you
are looking at and show how many of each there are, and the thin bar underneath
is the progress of the whole batch. **Play finished** plays everything that has
downloaded, in order, and **Clear finished** tidies away everything that
completed, taking it out of the links box too.

**Retry failed** at the bottom re-runs everything that failed in one go, and
tells you how many it will do. You do not have to wait for the batch to end —
retried downloads simply join the ones already running.

### Saving only a part

Click a card and press **Only a part…**, then type where to start and end. The
file gets the times in its name, such as `Title (1.30-2.15).mp4`. Needs FFmpeg.

### Adding links while downloads are running

You can keep pasting while a batch is going. New links are picked up and start
downloading on their own, without stopping anything or needing another press of
**Start** — the status line confirms what was added and how many are left to
go.

Taking a link out of the box removes it from the queue, unless it is already
downloading, in which case it is left to finish.

---

## Choosing video or audio

The **Format** box at the bottom of the window decides what you end up with.

- **Video (MP4)** — the normal choice. Use **Quality** in Settings to cap the
  resolution; it is a maximum, so a lower-quality source is not stretched to
  match. **Video codec** picks the kind of video stream:
  - **H.264** (the default) plays on every PC, phone and TV, and in the
    built-in player. YouTube offers it up to 1080p, so that is the most it
    gives even if Quality allows more.
  - **Best quality (any codec)** takes the highest resolution the site has,
    usually VP9 or AV1.
  - **VP9** or **AV1** ask for that codec specifically: smaller files, and
    higher resolutions than H.264.

  H.264 is what you always get: when a site has none, the video is converted
  after it downloads, which needs FFmpeg. VP9 and AV1 are preferences, so a
  site that does not offer them still downloads in whatever it has. VP9 and AV1 need a graphics card that decodes
  them; on a PC without one they play as a black screen, and the built-in
  player offers to convert them (see [The player](#the-player)).
- **Audio: MP3, M4A, Opus, FLAC or WAV** — the soundtrack only. **Bitrate**
  applies to MP3, M4A and Opus; FLAC and WAV are lossless so it is ignored.

Pick an audio format before downloading music, or you will get video files with
the music inside them.

---

## Playlists, channels and Spotify

### Playlists and channels

On by default. A playlist, channel, album or set link is read once when you
press Start and queued as the individual videos behind it, each with its own
card.

- **Videos per playlist** caps how many one link contributes. Useful against a
  channel with thousands of uploads. `All` takes every one.
- **Save each playlist in its own subfolder** keeps things tidy by putting each
  playlist's videos in a folder named after it.
- Turn the whole thing off and a playlist link brings down just one video.

A link that cannot be opened as a playlist — a YouTube mix, a private list —
quietly falls back to downloading the single video it points at.

### Live TV

**TV** has free live channels from around the world. Browse them by country,
category or language, type to search, and double-click one to watch it.

The lists come from [iptv-org](https://github.com/iptv-org/iptv) and
[Free-TV](https://github.com/Free-TV/IPTV). The app does not run the channels:
each one plays straight from its own sender, so some are off the air at times,
or closed to some countries. Channels that only answer a certain browser are
left out, as the player can't pass for one.

### Following channels and artists

**Following** looks for new uploads from the YouTube channels, artists and
playlists you choose. Type a name and press **Find**, or paste a link, then
press **Follow**.

- What is new is listed there, and the system tray shows a message when the
  window is closed. The app looks every six hours while it is running.
- Tick a channel to have its new uploads downloaded by themselves, with your
  current **Format** setting.

### Posts with several photos or clips

An Instagram carousel is one post holding several items. It stays as one card
and saves every item as its own file. Download these as video: a photo has no
soundtrack, so an audio format will fail on it.

### Spotify links

Spotify's own audio is copy-protected and cannot be downloaded — not here, not
anywhere. What this app does instead is read a Spotify link to see *what is on
it*, then find each track on **YouTube Music** or **SoundCloud** (your choice
under **Find tracks on**) and download that. YouTube Music has the recording
itself, not the "Official Video" with its longer intro. A song it does not have
is looked for on YouTube, which only gives an official video when nothing else
matches.

No Spotify account, login or setup is needed. Paste a track, album, playlist or
artist link and each track becomes its own card, showing `Artist — Title` until
the matched video's own title arrives.

Because it works by searching, a track with a vague name can occasionally match
the wrong upload — the card always shows what actually came down. Set an audio
format first if you want music files.

---

## Finding videos without a link

The **Search** tab searches YouTube, SoundCloud, Bilibili, Niconico and Yahoo
Video. Type a query, pick a site, and tick the results you want, then press
**Add selected to queue** — or double-click a single result. Pasting a link
into the search box just adds it to the queue. **Play** streams the ticked (or
highlighted) results in the player without downloading them, and right-clicking
a result offers the same.

---

## The player

The app has its own player, so you can watch or listen without leaving it. It
opens from **Player** at the top of the window, from **Play** on a finished
card, by double-clicking a row in History, or from **Play** in Search. It also
opens any media file you start the app with, such as from **Open with**.

- **Play / pause, seek, volume, fullscreen** — click anywhere on the progress
  bar to jump there, and double-click the picture for fullscreen. In fullscreen
  the controls hide while it plays and come back when you move the mouse.
- **The queue** on the right is what plays next. **Play** starts something now
  and puts it after what was playing; **Add to the player queue** (right-click)
  puts it at the end. Drag to reorder, **Del** removes, and **+** adds files from
  disk. The repeat button cycles off, the whole queue, or one item.
- **Audio** shows its artwork, or a placeholder, instead of a black screen.
- **Streaming** plays a link without downloading it. With an audio format chosen
  in **Format**, only the sound is streamed.
- **Download** (⬇, shown while something streams) saves what's playing with
  your current **Format** setting, and starts downloading straight away. You
  can also right-click a streamed item in the queue and choose **Download**.
- **Shuffle** and **−10 / +10** second skip buttons sit beside the play button,
  with **playback speed** (0.5× to 2×, at the same pitch) in the row below.
- **Sound** changes the key by up to six semitones at the same speed, and has a
  five-band equalizer with presets such as Full bass & treble. A change takes a few
  seconds to be heard, needs FFmpeg, and works on anything up to an hour long.
- **Sleep** stops playing after 15 to 90 minutes, or when the current item ends.
- **Karaoke** turns the singing down and shows the lyrics in large text, a few
  seconds after you press it. It needs FFmpeg, and works best on studio
  recordings: backing singers and echo can stay, and a mono recording can't be
  changed. **Singer** keeps a little of the voice as a guide. The next song in
  the queue is prepared while this one plays.
- **Radio:** right-click a YouTube item in the queue and choose **Start radio
  from this** to replace what follows it with similar songs. **Autoplay**
  (📻 beside UP NEXT) does the same when the queue runs out, so the music keeps
  going. Turn it off to have playback stop at the end of the queue.

Keys: **Space** or **K** play/pause, **←/→** skip 5 seconds, **J/L** 10 seconds,
**↑/↓** volume, **M** mute, **F** fullscreen, **Esc** leaves fullscreen,
**N/P** next and previous, **Q** shows or hides the queue, **S** shuffle, **R** karaoke,
**E** key and equalizer, **[ / ]** slower and faster.

**Black screen with sound?** The player decodes H.264 on every PC, but VP9, AV1
and HEVC only where the graphics card can, and many cannot. When that happens
it says so and offers **Convert to H.264**, which uses FFmpeg to re-encode the
picture and puts the converted file in place of the original, under the same
name, so History still finds it. It takes roughly as long as the video plays
for, needs FFmpeg (see [About FFmpeg](#about-ffmpeg)), and needs some free disk
space while it works.

---

## Subtitles

Settings has a **Subtitles** group that applies to the whole batch:

| Choice | Result |
|---|---|
| **No subtitles** | Nothing extra. |
| **Save as .srt file** | Captions saved next to the video. |
| **Embed in the video** | Captions become a track inside the MP4, switchable in any player. |
| **Embed and keep the file** | Both. |

**Languages** takes codes separated by commas or spaces (`en, es`), or `all`
for every language offered. Auto-generated captions can be accepted when
there is no human-made track.

Subtitles never cost you the video. If a video has none in the languages you
asked for, or the captions will not download, you still get the video and the
card says `no subtitles`.

---

## When downloads start failing

Ask a site for a lot in a short time and it starts refusing — often with errors
that look like the video is gone when really you are just going too fast.

Two settings under **Download options** handle it:

- **Pause between requests** puts a gap between requests. This is the one that
  prevents the problem. `Off` goes as fast as possible.
- **Retry if throttled** gives a refused download more goes before giving up.

When it happens, the whole batch waits rather than just the one download,
because the block is on your connection. Those cards read `Holding off`. A
video that genuinely is unavailable still fails straight away.

If it keeps happening, lower **Workers**, raise the pause, or come back later.

---

## Settings worth knowing

| Setting | Does |
|---|---|
| **Output folder** | Where files are saved. |
| **Quality** | Maximum video height. |
| **Mode / Workers** | Sequential does one at a time; Parallel does up to five at once. |
| **Skip files that already exist** | Leaves alone anything already in the output folder, so a re-run picks up where it left off. |
| **FFmpeg path** | Only needed if you want your own FFmpeg instead of the included one. |
| **Incognito** | Stops downloads being recorded in History. |

Settings are saved when a download starts and when you close the app.

---

## History and the system tray

The **History** tab lists everything downloaded, with the time, title, status
and where it went. Double-click a row to play it (or open its folder, if it is
not something that plays), and right-click for more. **Clear** empties it.

If you would rather it kept no list, tick **Incognito** under **Privacy** in
Settings. While it is on, finished downloads are not added to History and
nothing is written to the history file — the History tab says so at the top, so
you are never left wondering why it is not filling up. Anything already in
History stays until you clear it, and `download.log` still records activity so
problems can be looked into.

Closing the window keeps the app running in the system tray so downloads carry
on. Click the tray icon or start the app again to bring it back, or right-click the icon and choose **Exit**
to quit properly. If a batch is still running, it will ask before closing.

---

## If something goes wrong

| Problem | Try this |
|---|---|
| A download failed | Read the reason on the card, then press **Retry** — many failures are temporary. |
| Lots of failures at once | The site is probably rate limiting you. See [When downloads start failing](#when-downloads-start-failing). |
| Audio formats are not working | FFmpeg is missing. In Settings, press **Download** next to the FFmpeg path. The installer version already has it. |
| The wrong song downloaded from a Spotify link | It matched the wrong upload. Remove that card and paste the correct video link instead. |
| A video downloads with no subtitles | It had none in the languages you asked for. Try adding more languages, or `all`. |
| The app closed by itself | `crash.log` next to the app records what it was doing at the time. Attaching it to a bug report is the single most useful thing you can do. |
| Something else | `download.log` next to the app records every download, with timestamps and errors. |

---

## About FFmpeg

The app uses FFmpeg to convert audio, join separate video and audio streams,
and handle subtitles. The installer includes it, so there is nothing to do. The
portable version downloads it once, when it first needs it.

The included FFmpeg is licensed under the GNU General Public License v3. Its
licence and a note saying where to get its source are in the `ffmpeg` folder
beside the app. You are free to delete that folder and point the FFmpeg path in
Settings at your own copy.
