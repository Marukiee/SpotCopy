# SpotCopy

[![License](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android-3DDC84)](#build)
[![Mac](https://img.shields.io/badge/platform-macOS%2026-blue)](mac/README.md)

English | [Nederlands](README.nl.md)

**A music player for Android and the Mac that looks and feels like Spotify, for your own music.** It plays what is on your phone and on your Navidrome server, and sends it to your Sonos speakers. No Spotify account and no Spotify content: your own library in a familiar coat.

SpotCopy is a working name and the app is young: it plays the music on your phone and on your Navidrome server, here or on your Sonos speakers.

## Screenshots

<p>
  <img src="docs/screenshots/home.png" width="200" alt="home">
  <img src="docs/screenshots/library.png" width="200" alt="library">
  <img src="docs/screenshots/album.png" width="200" alt="album">
  <img src="docs/screenshots/player.png" width="200" alt="player">
</p>

## What it does

- **Spotify's layout.** Home with shortcuts and rows, Search with browse tiles, Your Library with filters and a grid, pages for albums, playlists, mixes and artists, Now Playing, the queue, lyrics and the device picker.
- **Real playback.** Media3 in the background, with the notification, lock screen and headphone controls, shuffle and repeat.
- **Your own lists.** Liked Songs, playlists you make, mixes per genre and what you played last, kept on the phone.
- **Your own sources.** Music on this phone and on a Navidrome (Subsonic) server side by side, with a filter for each.
- **Sonos.** Pick a room in the device sheet and the song moves there; add rooms to the group, set the volume, or take it back to the phone.
- **Not Spotify.** No Spotify name, logo or files: its own app icon, its own icons and drawn sample covers.

## Mac

The Mac app lives in [mac/](mac/README.md): the same look, the same Navidrome library, Sonos and your phone as a remote player. Download `SpotCopy-v<version>-macOS.zip` from the newest *SpotCopy for Mac* release on the [releases page](https://github.com/Marukiee/SpotCopy/releases); after that it updates itself. Mac releases are tagged `mac-v<version>`.

## Install

There is no Android release yet. Build a debug APK yourself (see below) and install it with `adb install`. On first start, allow access to music so SpotCopy can see what is on the phone.

## Build

You need JDK 21 and the Android SDK with platform 37.

```bash
./gradlew :app:assembleDebug
```

Spotify songs play on the phone through the Spotify app, with Spotify's App Remote SDK. That file is Spotify's and stays out of this repository; fetch it once (checked against its checksum) before building:

```bash
sh tools/fetch_spotify_sdk.sh
```

Without it a debug build still works, only Spotify songs don't play on the phone; a release build stops and says so.

The APK lands in `app/build/outputs/apk/debug/`. To try it on an emulator without real music, see [docs/SAMPLE.md](docs/SAMPLE.md). What comes next is in [docs/ROADMAP.md](docs/ROADMAP.md).

## License

AGPL-3.0, see [LICENSE](LICENSE). The typeface is Figtree under the SIL Open Font License 1.1, see [docs/licenses](docs/licenses). Made by Mark Maakt Media.
