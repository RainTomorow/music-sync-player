# Gramophone+ (music-sync fork)

A private fork of [Gramophone](https://github.com/FoedusProgramme/Gramophone) for the [music-sync](https://github.com/RainTomorow/music-sync) setup. It installs as **com.musicsync.player** ("Gramophone+") next to the upstream app.

**Download:** the `latest` release of this repo has the APK from the newest `main` build. Every CI build is signed with the same key (kept in the `KEYSTORE_*` secrets), so updates install over each other.

## What the fork adds

| | |
|---|---|
| **Black theme** | Settings > Appearance > App theme > **Black**: always dark, every surface pure #000. The upstream "pure black in dark theme" switch still works for system-following dark mode. |
| **Tag editor** | Song menu > *Edit tags*, or long-press the cover in the player. Title, artist, album, album artist, year, track, disc, genre, cover and lyrics. The lyrics box has LRC tools: shift ±0.5 s, strip timestamps, and a warning when timestamps run past the end of the track. FLAC, MP3, M4A/ALAC, Ogg and WAV. |
| **Auto-fill** | ✨ in the editor: looks up the original release on MusicBrainz, the cover and verified lyrics, then shows a per-field "was / found" list to accept. *Find online* lists every lyrics candidate with its score and the reason the others were rejected. |
| **Auto-tag (fill missing)** | On songs, albums, artists and playlists. Fills only empty fields, never replaces synced lyrics, and upgrades plain lyrics to synced ones. One permission dialog per batch. |
| **Bit-perfect USB output** | Settings > Audio > Output (Android 14+). Asks Android for a USB DAC mixer in each track's exact sample rate, bit depth and channel layout. If the DAC has no bit-perfect mode for a format, it still uses the track's sample rate, so nothing is resampled. While it is on, ReplayGain, volume boost and offload are off. The *Current state* line and the player's audio-info dialog ("Bit perfect" mix-port flag) show what is active. |
| **Live M3U sync** | When music-sync, a file manager or a PC adds, edits or deletes an `.m3u`/`.m3u8`, playlists update when the app comes to the foreground (and every minute while it is open). Edits made in the app rewrite the `.m3u`, which music-sync then uploads. |

### How matching works
The online lookups use the same rules as the music-sync Pi tagger. The `autotag` module is a Kotlin port of `lyrics.py` and of the album/cover logic in `bot.py`:
- **Sources:** lyrics from LRCLIB, then NetEase, then Genius. Release data from MusicBrainz (title and length verified, earliest proper album). Covers from the Cover Art Archive, iTunes or Deezer.
- **Matching:** Unicode-aware, and compares Cyrillic to Latin by transliteration (`Зима` = `Zima`).
- **Synced lyrics** must fit the track length; otherwise they are only used as plain text.
- **Rejected:** translations, karaoke, live and remix versions.
- **Parity:** a fixture generated from `lyrics.py` (2,950 title pairs, 1,913 artist pairs, 400 queries, 1,440 candidate scorings) must match the Kotlin port exactly (`autotag/src/test`).

### How tag writing stays safe
1. `tagio` edits a scratch copy with jaudiotagger (LGPL).
2. Only the byte range that changed is written back into the original. The file keeps its inode and MediaStore id, so queue, playlists and favourites stay valid. A tag edit that fits the existing padding touches a few KB.
3. The overwritten bytes are backed up first and written back if anything fails.

Field mapping matches the Pi's `manual_tagger.py`:
- lyrics go to Vorbis `LYRICS`, ID3 `USLT` and MP4 `©lyr`;
- track and disc are written as `n` or `n/total`.

## Build
- **CI:** `.github/workflows/build.yml` builds `:app:assembleRelease` on every push to `main`, after the JVM tests (`:autotag:test :tagio:test`).
- **Locally:** `git submodule update --init --recursive`, put `releaseType=SelfBuilt` in `package.properties`, then `./gradlew :app:assembleRelease`.
- **Upstream updates:** `git fetch upstream && git merge upstream/beta`. Fork code lives in `app/src/main/java/org/akanework/gramophone/plus/`, `autotag/` and `tagio/`. Changes to upstream files are small and marked in commit messages.

---

# Gramophone
![GitHub](https://img.shields.io/github/license/FoedusProgramme/Gramophone?style=flat-square&logoColor=white&labelColor=black&color=white)
![GitHub tag (with filter)](https://img.shields.io/github/v/tag/FoedusProgramme/Gramophone?style=flat-square&logoColor=white&labelColor=black&color=white)
[![Static Badge](https://img.shields.io/badge/Telegram-Content?style=flat-square&logo=telegram&logoColor=black&color=white)](https://t.me/FoedusProgramme)

[日本語](./readme_ja.md)

A sane music player built with media3 and the Material Design library that is following Android's standard strictly.

[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png"
     alt="Get it on F-Droid"
     height="80">](https://f-droid.org/packages/org.akanework.gramophone/)
[<img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroid.png" alt="Get it on IzzyOnDroid" height="80">](https://apt.izzysoft.de/fdroid/index/apk/org.akanework.gramophone)
[<img src="https://play.google.com/intl/en_us/badges/images/generic/en-play-badge.png" alt="Get it on Google Play" height="80">](https://play.google.com/store/apps/details?id=org.akanework.gramophone&utm_source=github.com&utm_campaign=readme)

## Features
- Light, stable, and minimalistic
- Up-to-date Material 3 design and theme
  - Dynamic player UI Monet color
  - Monet themed icon (Android 12+)
- Music library features
  - Search and browse for your favourite music
  - Uses MediaStore to quickly access on-device music
  - List and grid views
  - Browse songs by folder and filesystem
  - Natural sorting and various other sorting options
  - Playlist support
- Synced lyrics
  - LRC, TTML, SRT
  - Supports word/syllable Karaoke lyrics synchronization
- Full support for ReplayGain 2.0
- Support for system/third-party Equalizer apps

## Screenshots
| ![Screenshot 1](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_1.jpg) | ![Screenshot 2](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_2.jpg) | ![Screenshot 3](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_3.jpg) |
|------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------|
| ![Screenshot 4](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_4.jpg) | ![Screenshot 5](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_5.jpg) | ![Screenshot 6](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_6.jpg) |
| ![Screenshot 7](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_7.jpg) | ![Screenshot 8](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/metadata/android/en-US/images/phoneScreenshots/screenshot_8.jpg) | ![Screenshot 9](https://raw.githubusercontent.com/FoedusProgramme/Gramophone/beta/fastlane/screenshot_9.jpg) |


## Installation
You can download the latest stable version of the app from either [GitHub releases](https://github.com/FoedusProgramme/Gramophone/releases/latest), [F-Droid](https://f-droid.org/packages/org.akanework.gramophone/), or from [IzzyOnDroid](https://apt.izzysoft.de/fdroid/index/apk/org.akanework.gramophone).

Beta versions and sneak peeks are available in the [telegram channel](https://t.me/FoedusProgramme) or [chat](https://t.me/FoedusDiscussion).

## Building
To build this app, you will need the latest beta version of [Android Studio](https://developer.android.com/studio) and a fast network.

### 1. Submodules

Gramophone includes certain dependencies such as media3 as git submodule. Make sure you download git submodules by running `git submodule update --init --recursive` before trying to build Gramophone.

### 2. Set up package type
Gramophone has a package type that indicates the source of the application package. Package type string is extracted from an external file named `package.properties`.

Simply open your favorite text editor, type `releaseType=SelfBuilt`, and save it in the root folder of the repository as `package.properties`.

### 3. Start the build
Launch Android Studio and import your own app signing signature. You should be able to build Gramophone now.

## License
This project is licensed under the GNU General Public License v3.0 - see the [LICENSE](https://github.com/FoedusProgramme/Gramophone/blob/beta/LICENSE) file for details.

## Translation
<a href="https://hosted.weblate.org/engage/gramophone/">
<img src="https://hosted.weblate.org/widget/gramophone/strings-xml/horizontal-auto.svg" alt="Translation status" />
</a>

## Notice
- Discussion chat: [Telegram](https://t.me/FoedusDiscussion)
- GitHub/F-Droid/IzzyOnDroid certificate SHA-256 digest: f451197ad7b80bd1bc981ba38a2c49d471856fb38bcc333676d6e8f8f3ce5d6e
- Play Store certificate SHA-256 digest: 178869b0f9130d145b53404df4d4e5e311095406cb3c51a3e7a4b03bb3e87786

## FAQ

**Why can't I see songs shorter than 60 seconds?**
Gramophone hides songs shorter than 60 seconds by default. You can change it in _Three dots > Settings > Behaviour_ (set the setting to 0 to show all songs).

**I changed the minimum song length setting, but some songs are still missing!**
Make sure you haven't excluded the folder in _Behaviour > Folder blacklist_.
Then, try to reboot your phone, then wait a few minutes (this will rescan the system-wide media database that Gramophone uses to find songs).
If it's still not visible, your system version may not support scanning this file extension: this is most commonly observed for .opus, which will only be scanned since Android 10 (pro tip: rename your .opus file to .ogg, and it will be detected on Android 6 and later).

**My song isn't playing! / My song is playing, but it's completely silent, yet the volume is turned up!**
Please note that Gramophone relies on system media codecs to make the app smaller. This means
- int32 (32-bit) FLAC files will only work on Android 14 or later
- FLAC files often do work even on versions prior to Android 8, but are only officially supported on Android 8 or later
- xHE-AAC files in general will only work on Android 9 or later
- Dolby Digital (AC-3) / Dolby Digital Plus (E-AC-3) / AC-4 requires a device that has licensed decoders for these formats

There is one exception: ALAC files can be played even without the system ALAC decoder as Gramophone includes an extremely lightweight Java ALAC decoder.

## Friends
[SongSync](https://github.com/lambada10/songsync)
