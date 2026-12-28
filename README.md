# Lumo Player

A local video player for Android in the style of MX Player: a folder-based library and a
gesture-driven player that falls back to software (FFmpeg) decoding when the phone's hardware
can't play a file.

"Lumo Player" is a placeholder name. Change it in `app/src/main/res/values/strings.xml`
(`app_name`); the package id is `applicationId` in `app/build.gradle.kts`.

## What it does

**Library**
- Finds every video on the phone and groups them by folder
- List or grid view, search, sort by name / date / size / length
- Thumbnails with length, and a progress bar on videos you have started
- Per-video menu: play, share, properties, delete
- Open a network stream by URL (http, https, HLS, DASH)
- Shows up in "Open with" for video files in other apps

**Player**
- Swipe sideways to seek; swipe up/down on the left for brightness, on the right for volume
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
The APK is written to `app/build/outputs/apk/debug/`.

## Versions

| Piece | Version |
|---|---|
| Android Gradle plugin | 9.5.1 (Kotlin is built in) |
| Gradle | 9.9.0 |
| compileSdk / targetSdk | 36 |
| minSdk | 26 (Android 8.0) |
| Media3 (ExoPlayer) | 1.11.1 |
| nextlib-media3ext (FFmpeg decoders) | 1.11.1-0.19.0 |

Media3 and nextlib are a matched pair: the first part of the nextlib version is the Media3
version it was built against. Upgrade them together.

## Where things are

```
app/src/main/java/com/lumo/player/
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
- Renaming or moving files, hidden / private folders
- A separate music player

## Licences of the libraries

Media3 is Apache 2.0. nextlib bundles FFmpeg; check its licence terms
(https://github.com/anilbeesetti/nextlib) before publishing an app that includes it.
Icons are Material Design icons (Apache 2.0).
