# Video Batch Downloader for Android

The Android version of Video Batch Downloader. It's a native Kotlin / Jetpack
Compose app built on [youtubedl-android](https://github.com/yausername/youtubedl-android),
which bundles yt-dlp, Python and FFmpeg into the app. Downloads work the same
way as on the desktop app.

## What it does

- **Downloads tab:** paste one link per line, choose **Video** or **Audio
  only**, and tap **Start download**. Each video gets a card with its progress,
  and you can cancel it, retry it, or open it when it's done.
- **Share to download:** in YouTube, Spotify, a browser or any other app,
  choose **Share → Download now**. The download starts right away with your
  current settings, and you stay in the app you shared from. Choose **Share →
  Video Batch Downloader** instead to open the app with the link in the box,
  so you can pick Play or change settings first.
- **Open with:** the app also offers itself for YouTube, YouTube Music and
  Spotify web links. Android 12 and newer only sends such links to an app the
  user allows: **Settings → Open YouTube and Spotify links here** opens the
  screen where you add them.
- **Make it yours:** Settings → Appearance has light, dark or system theme,
  your wallpaper's colours (Android 12+), ten preset colours or a **Custom**
  colour you mix from a hue and a strength, tinted backgrounds, and pure
  black for OLED screens. Colour changes fade in smoothly. **Screen
  transitions** can slide, fade or be turned off.
- **How to use the app:** short step-by-step guides, behind **?** on Home and at the top
  of Settings.
- **Update notices:** the app looks for a new version twice a day, even while it is
  closed, and shows a notification when one is out.
- **Playlists and channels** are split into one card per video. You can limit
  how many videos are taken, and each playlist can go into its own folder.
- **Spotify links** (tracks, albums, playlists) are read for their track
  names. Each track is then found on YouTube Music, else YouTube (or on
  SoundCloud, if you choose it for downloads), because Spotify's own audio is
  DRM-protected. An official video is only used when nothing else matches.
- **Search tab:** search YouTube, SoundCloud, Bilibili or Niconico, tick the
  results you want, and download them.
- **Video is always H.264 in MP4**, up to 1080p. It plays on every phone and
  PC. When a site offers no H.264 at all, the app converts the video after
  downloading it, which can take a while for a long one.
- **Audio** can be MP3, M4A, Opus, FLAC or WAV.
- Downloads **carry on in the background**, with a progress notification. If
  Android closes the app before they are done, they start again when you next open it.
- **Play without downloading:** tap ▶ on a YouTube search result, or
  **Play** beside **Download** for pasted links, playlists, channels and
  Spotify links. Audio streams from YouTube, with the next songs looked up
  early so they start at once. Songs you've played are kept in a 500 MB
  cache so replays use no data. Settings has a quality for Wi-Fi and one for
  mobile data (Normal about 130 kbps, Data saver about 50 kbps). The player's
  ⬇ button saves the song that's playing. SoundCloud and the other search
  sites are download-only for now, because SoundCloud serves only HLS streams.
- **A music home:** the **Home** tab has recently played songs, mixes made
  from the artists you play most, quick picks and your playlists. **♥** a
  song in the player, its notification or any ⋮ menu to add it to Liked
  songs. **Library → Playlists** lets you make playlists, rename them, move
  songs up or down, and import a Spotify or YouTube playlist from its link. Spotify shares only the
  first 100 songs of a playlist.
- In the player, swipe the cover to turn to the lyrics and back. **Audio / Video** at the
  top swaps the cover for the video; the choice stays until you change it.
- **Karaoke**, under the lyrics, turns the singing down as the song plays and makes the words
  bigger. **Singer** keeps a little of the voice as a guide. It works best on studio
  recordings; a mono recording can't be changed.
- **Key and equalizer** (player ⋮) raises or lowers a song by up to six semitones at the
  same speed, and has a five-band equalizer with presets such as Full bass & treble.
- **Sleep timer** (player ⋮) pauses after 5 to 90 minutes, or when the song ends.
- **Home-screen widget** with the cover, like, play and next.
- **Live TV:** free channels from around the world, from **Home**. Browse them by country, category or
  language, and search by name or kind. The lists come from [iptv-org](https://github.com/iptv-org/iptv)
  and [Free-TV](https://github.com/Free-TV/IPTV), and each channel plays straight from its own
  sender, so some are off the air or closed to some countries. Many channels are only sent over
  plain http, so the app allows it.
- **Following:** follow YouTube channels, artists and playlists from **Home**. The app looks
  for new uploads every six hours, even while it is closed, and notifies you. Switch one on to
  download its new uploads by itself, on Wi-Fi only.
- **Only save a part** of a video or song, from one time to another, in **Downloads** or from
  ⬇ in the player.
- Pick the seek bar's look (Line, Wave, Bars, Beads, Liquid or Comet), colour, motion and size
  in Settings or the player's ⋮ menu.
  **Start radio** on any song queues songs like it, and **Autoplay** keeps the
  music going when the queue runs out. Search on **YouTube Music** finds songs
  with their artist, length and cover. The queue comes back, paused, the next
  time you open the app. Likes, playlists and history are stored only on the
  phone.
- **Built-in player:** tap **Play** on a finished card, or anything in the
  **Library** tab, which lists everything the app has saved. Playback has a
  queue, shuffle, repeat, speed control, 10-second skips and full-screen
  video. It keeps playing in the background, with controls in the
  notification and on the lock screen. A mini player sits above the tabs.
- **Import from the phone:** **Library → On this phone → Import** adds songs and videos you
  already have, or a whole folder, without copying them, and looks up the songs' lyrics. They can
  be liked, added to playlists, searched and sorted like everything else.
- **Recommended and trending playlists** on **Home**, from Spotify and YouTube Music. They follow
  what you search for on YouTube Music and play; that history stays on the phone, though the
  searches themselves are looked up on YouTube Music and iTunes.
- **Settings → Backup** saves playlists and likes to a file and restores them.
- **Android Auto** can browse liked songs, recent ones, music on the phone and playlists. Apps from
  outside Google Play only show there with **Unknown sources** on in Android Auto's developer settings.
- **yt-dlp updates itself** once a day, and Settings has an **Update now**
  button. Sites change often, and an old yt-dlp is the usual reason downloads
  start failing.

Files are saved to **Download/Video Batch Downloader** on the phone, so the
gallery, music player and file manager all see them.

## Installing

The app isn't on Google Play, because Play doesn't allow YouTube downloaders.
Install the APK directly:

| APK | For |
|---|---|
| `app-arm64-v8a-release.apk` | Almost every phone from the last several years. Pick this if unsure. |
| `app-armeabi-v7a-release.apk` | Older 32-bit phones. |
| `app-x86_64-release.apk` | The Android emulator and a few tablets. |

Each APK is about 70 MB, because it carries its own Python and FFmpeg. The
app needs Android 7.0 or newer.

## Building

You need JDK 17 and the Android SDK (platform 36). Put the SDK's location in
`local.properties` (`sdk.dir=...`); Android Studio does this for you. Then:

```powershell
cd android
.\gradlew.bat assembleDebug
```

The APKs are written to `app/build/outputs/apk/debug/`. Install one on a
phone that has USB debugging turned on:

```powershell
adb install -r app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
```

### Release builds

`.\gradlew.bat assembleRelease` signs with your own key when
`android/keystore.properties` exists:

```properties
storeFile=release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without that file, release builds are left unsigned and do not install; use a
debug build for testing. Keep one key for every release you publish, because
Android only lets an APK update an installed app that was signed with the same key.
Never commit the key or `keystore.properties`; `.gitignore` already excludes
them.

## License note

youtubedl-android is GPL-3.0. Because this app includes it, any APK you
distribute must be under GPL-3.0 too, with the source available. The source
is in this repository.
