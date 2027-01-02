<picture>
  <source media="(prefers-color-scheme: dark)" srcset="branding/logo_dark.png">
  <img alt="Pettagam (பெட்டகம்)" src="branding/logo_light.png" width="600">
</picture>

# Pettagam (பெட்டகம்)

*Pettagam* is Tamil for "treasure chest": one place to watch, download and keep your videos.

A local video player for Android in the style of MX Player: a folder-based library and a
gesture-driven player that falls back to software (FFmpeg) decoding when the phone's hardware
can't play a file.

The app was first called Lumo Player; its package id (`com.pettagam.player`) is unchanged so existing
installs update in place. Logo and icon sources are in `branding/`.

## What it does

**Themes** (⋮ → Theme)
- Android (Material), **Windows 11**, **macOS** or **Linux (GNOME)**
- Each changes the folder icons (yellow Windows folders, blue macOS folders, Adwaita folders),
  file-type icons, font (Open Sans, Inter or Cantarell, close open-source matches for Segoe UI,
  San Francisco and Cantarell), accent colour, background colours and corner roundness
- Videos show a file-type tag coloured by format (MP4 blue, MKV purple, AVI orange…); with
  thumbnails turned off, a desktop-style file icon is shown instead

**Library**
- View settings dialog (toolbar button), styled after MX Player:
  - View mode: **All folders** (flat folder list), **Files** (every video), **Folders** (real folder tree)
  - Layout: list or grid
  - Sort by title, date, played time, status, length, size, resolution, path, frame rate or type, in either order
  - Fields: choose which details each video shows (thumbnail, length, file extension, played time,
    resolution, frame rate, path, size, date). The folder path is hidden unless "Path" is ticked
  - Advanced: length over thumbnail, show hidden files and folders, recognize .nomedia, and
    show videos in the Android system folder (off by default, so app caches stay out of the list)
- Grid view uses compact folder tiles, about five per row like a desktop file manager (CX File
  Explorer); videos keep large thumbnails
- Folders show their video count and a coloured size label (green under 1 GB, amber 1–5 GB, red 5 GB+)
- Rounded red **NEW** badge on the thumbnail of videos added in the last 7 days and not yet played;
  folders get a round badge on their icon with the number of new videos
- Multi-select: long-press a video, then tap others. The toolbar shows "3 / 49 selected" and the
  total size; play, share, properties (count, total size, total length), select all, or delete them all
- **Storage dashboard** (chart button): totals, folders ranked by size or by number of videos with
  a share bar, file types, and the largest videos. Tap a folder to open it, a video to play it
- Video menu as a bottom sheet: favourite, add to playlist, share, rename, properties, delete
- Favourites and playlists appear at the top of the first screen
- Thumbnails with a progress bar on videos you have started
- Search, open a network stream by URL (http, https, HLS, DASH)
- Shows up in "Open with" for video files in other apps

**Downloader**
- Download button in the top bar, or **Share → Download with Pettagam** from another app
- Paste a link from YouTube, Instagram, Facebook, X (Twitter) and the many other sites
  [yt-dlp](https://github.com/yt-dlp/yt-dlp) supports
- Preview with title, thumbnail and length; choose best quality, 4K–144p, original-quality audio
  (M4A) or MP3, each with its file type and size
- Live progress while downloading: "3.1 MB of 23.9 MB • 1.2 MB/s • 0:16 left", showing whether the
  video or audio part is downloading, then joining / converting / saving; also in the notification
- **Whole playlists:** paste a playlist link (or a video link that's part of one), tick the videos
  you want, pick one quality for all, and they download one after another into
  Movies/Pettagam/<playlist name>
- **Search songs:** a second tab next to "Paste link". Type a movie, actor or singer name, keep to
  official (verified) channels, tick results, load more, and download
  them as MP3 (128, 192 or 320 kbps), M4A (about 128 kbps) or video into one folder
- **Multi-part downloading**, like Internet Download Manager: big files are split into 4, 8 or 16
  parts fetched at the same time (aria2c) and joined into one file; streamed formats fetch that
  many pieces at once. Set in ⋮ → Parts per download (default 8)
- While a multi-part download runs, **Show parts** draws an IDM-style bar of the whole file with
  each part's start and progress, and lists every part's downloaded / total size (read from
  aria2c's progress file every second)
- Downloads run in the background one at a time; cancel or retry
- Videos are saved to Movies/Pettagam (and appear in the library), audio to Music/Pettagam
- yt-dlp updates itself to the newest nightly build before first use and then daily, because an
  outdated yt-dlp is the usual cause of YouTube's "Sign in to confirm you're not a bot". If YouTube
  still asks, the app retries through other YouTube clients (tv_simply, android_vr, mweb).
  **Update downloader** in the menu forces an update
- Private posts and posts that need a login can't be downloaded. Only download videos you own or
  have permission to save: YouTube's terms forbid downloading outside its app, which is also why
  this feature keeps the app off Google Play

**Player**
- Swipe sideways to seek; swipe up/down on the left for brightness, on the right for volume,
  with an animated level bar
- Double tap left/right to jump 10 seconds, double tap the centre to play/pause
- Pinch to zoom; fit / stretch / crop button
- Resumes each video where you stopped
- Subtitles: embedded tracks, or pick an `.srt/.ass/.ssa/.vtt` file; adjustable size. A subtitle file with the
  same name next to the video is loaded automatically when Android allows the app to read it
- Audio track selection
- Playback speed 0.25x to 4x
- Hardware decoding with automatic software fallback, or force software from the menu
- Screen lock, rotate button, automatic landscape/portrait from the video's shape
- Previous / next within the folder, repeat one / all
- A-B repeat, sleep timer
- Picture-in-picture (button, and optionally automatic when you leave the app)

## Build it

### Android Studio
1. Install the current stable Android Studio.
2. **File > Open** and choose this folder. The first sync downloads Gradle and the libraries.
3. Plug in a phone with USB debugging on (or start an emulator) and press **Run**.

If Android Studio says the Android Gradle plugin version is not supported, update Android
Studio; this project uses Android Gradle plugin 9.5.

### Without Android Studio
Push this folder to a GitHub repository. The included workflow
(`.github/workflows/build.yml`) builds a debug APK on every push; download it from the run's
**Artifacts** section and install it on your phone.

### Command line
```
./gradlew assembleDebug
```
The APKs are written to `app/build/outputs/apk/debug/`: one per processor type (arm64, armv7,
x86, x86_64) and a larger universal APK.

## Versions

| Piece | Version |
|---|---|
| Android Gradle plugin | 9.5.1 (Kotlin is built in) |
| Gradle | 9.9.0 |
| compileSdk / targetSdk | 36 |
| minSdk | 26 (Android 8.0) |
| Media3 (ExoPlayer) | 1.11.1 |
| nextlib-media3ext (FFmpeg decoders) | 1.11.1-0.19.0 |
| youtubedl-android (yt-dlp, Python, FFmpeg) | 0.17.3 |

Media3 and nextlib are a matched pair: the first part of the nextlib version is the Media3
version it was built against. Upgrade them together.

## Where things are

```
app/src/main/java/com/pettagam/player/
  MainActivity.kt            library screen (folders, videos, search, sort, delete)
  player/PlayerActivity.kt   player screen (playback, gestures, menus, picture-in-picture)
  data/VideoRepository.kt    reads the video list from Android's MediaStore
  data/Prefs.kt              settings and resume positions
  data/Models.kt             Video, Folder, play queue
  ui/Adapters.kt             list rows for folders and videos
  ui/ThumbnailLoader.kt      thumbnail loading and caching
app/src/main/res/layout/activity_player.xml   the player's on-screen controls
```

## Not included (MX Player has these)

- Background audio playback with a notification
- Kids lock, equalizer, online subtitle search
- Playing from network shares (SMB / FTP)
- File transfer, lock in private folder, convert to MP3, cut (trim)
- A separate music player

### Settings and bottom bar (2.2.0)
- Full-width bottom bar with a name under every icon: Home, Downloads, Storage, Settings
- Settings: Video (resume, screen fit, subtitle size, double-tap skip, software decoder, floating window), Downloads (Wi-Fi only, default quality, copied links, update downloader), Appearance (theme, library view) and About

### Cast to TV and downloader extras (2.1.0)
- Play on TV: cast to smart TVs (DLNA) and Chromecast / Google TV on the same Wi-Fi, with no closed-source SDK; the player becomes a remote, and a small controller sits above the tabs
- Downloads: pause and resume (keeps what was fetched), Pause all, "Download on Wi-Fi only", and a banner offering the link you copied
- The Downloads tab's count now shows on every screen

### Folder cards (1.9.0)
- Folders in grid view are small cards, two per row: name, number of videos and size on separate lines
- A folder from an app (Instagram, WhatsApp, Telegram, InShot…) shows that app's icon from your phone; Camera and Download get simple symbols
- Download screen: one scrolling row of site chips, and the "before you download" note behind an ⓘ button inside Get video

### New look (1.8.0)
- Header in the logo's maroon silk with gold title and icons; on the library, the search icon turns the header row into a search field
- Floating bottom tabs: Home, Downloads (with a count while downloading) and Storage
- Home shows a "Continue watching" row above your folders
- Storage: how much of the phone videos use, a stat strip, a donut of space per folder, top folders by size or count, and the largest videos
- Download link box: Paste when empty, Clear (✕) once a link is in it

### Download parts (1.7.0)
- Each download shows its percentage, "X MB of Y MB", speed, time left and number of parts
- Multi-part downloads show a thin bar split into one segment per part
- Tap the ⓘ button for Parts details: a summary, a map of the whole file and a progress ring for each part

## Website

https://kirubha7.github.io/Pettagam/ · [Privacy policy](https://kirubha7.github.io/Pettagam/privacy.html) · [Terms](https://kirubha7.github.io/Pettagam/terms.html)

## Licence

Fonts bundled for the themes are under the SIL Open Font License (see `licenses/`): Open Sans,
Inter and Cantarell.


Pettagam is free software under the GNU General Public License v3.0 (see `LICENSE`),
because it bundles the GPL-3.0 FFmpeg decoders from
[nextlib](https://github.com/anilbeesetti/nextlib). Media3 is Apache 2.0, and the icons are
Material Design icons (Apache 2.0).

## Download

Get the latest APK from the [Releases](https://github.com/kirubha7/Pettagam/releases) page.
It is a debug-signed build: Android will ask you to allow installing from unknown sources.
