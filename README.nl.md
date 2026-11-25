# SpotCopy

[![License](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android-3DDC84)](#bouwen)

[English](README.md) | Nederlands

**Een muziekspeler voor Android die eruitziet en werkt als Spotify, voor je eigen muziek.** Hij speelt wat op je telefoon en op je Navidrome-server staat, en stuurt het naar je Sonos-speakers. Geen Spotify-account en geen Spotify-inhoud: je eigen bibliotheek in een bekend jasje.

SpotCopy is een werknaam, en dit is een vroege ontwerpversie: elk scherm opent en reageert, maar er klinkt nog geen geluid.

## Screenshots

<p>
  <img src="docs/screenshots/home.png" width="200" alt="home">
  <img src="docs/screenshots/library.png" width="200" alt="library">
  <img src="docs/screenshots/album.png" width="200" alt="album">
  <img src="docs/screenshots/player.png" width="200" alt="player">
</p>

## Wat hij doet

- **De opbouw van Spotify.** Home met snelkoppelingen en rijen, Zoeken met tegels, Je bibliotheek met filters en een raster, pagina's voor albums, playlists, mixen en artiesten, de speler en de apparatenkeuze.
- **Je eigen bronnen.** Muziek op deze telefoon en op een Navidrome-server (Subsonic) naast elkaar, met voor elk een filter.
- **Sonos.** Kies een speaker of een groep in het apparatenpaneel, zoals in PixelPlayer.
- **Geen Spotify.** Geen naam, logo of bestanden van Spotify: een eigen app-icoon, eigen iconen en getekende voorbeeldhoezen.

## Installeren

Er is nog geen release. Bouw zelf een debug-APK (zie hieronder) en zet hem erop met `adb install`.

## Bouwen

Je hebt JDK 21 nodig en de Android SDK met platform 37.

```bash
./gradlew :app:assembleDebug
```

De APK komt in `app/build/outputs/apk/debug/`. Hij toont een getekende voorbeeldbibliotheek uit `app/src/sample`. Wil je je eigen muziek zien, lees dan [docs/PERSONAL.md](docs/PERSONAL.md). Wat er nog komt staat in [docs/ROADMAP.md](docs/ROADMAP.md).

## Licentie

AGPL-3.0, zie [LICENSE](LICENSE). Het lettertype is Google Sans Flex onder de SIL Open Font License 1.1, zie [docs/licenses](docs/licenses). Gemaakt door Mark Maakt Media.
