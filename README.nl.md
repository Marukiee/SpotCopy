# SpotCopy

[![License](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android-3DDC84)](#bouwen)
[![Mac](https://img.shields.io/badge/platform-macOS%2026-blue)](mac/README.nl.md)

[English](README.md) | Nederlands

**Een muziekspeler voor Android en de Mac die eruitziet en werkt als Spotify, voor je eigen muziek.** Hij speelt wat op je telefoon en op je Navidrome-server staat, en stuurt het naar je Sonos-speakers. Geen Spotify-account en geen Spotify-inhoud: je eigen bibliotheek in een bekend jasje.

SpotCopy is een werknaam en de app is jong: hij speelt de muziek op je telefoon en op je Navidrome-server, hier of op je Sonos-speakers.

## Screenshots

<p>
  <img src="docs/screenshots/home.png" width="200" alt="home">
  <img src="docs/screenshots/library.png" width="200" alt="library">
  <img src="docs/screenshots/album.png" width="200" alt="album">
  <img src="docs/screenshots/player.png" width="200" alt="player">
</p>

## Wat hij doet

- **De opbouw van Spotify.** Home met snelkoppelingen en rijen, Zoeken met tegels, Je bibliotheek met filters en een raster, pagina's voor albums, playlists, mixen en artiesten, de speler, de wachtrij, songteksten en de apparatenkeuze.
- **Echt afspelen.** Media3 op de achtergrond, met melding, bediening op het vergrendelscherm en via de koptelefoon, shuffle en herhalen.
- **Je eigen lijsten.** Liked Songs, playlists die je zelf maakt, mixen per genre en wat je laatst speelde, bewaard op de telefoon.
- **Je eigen bronnen.** Muziek op deze telefoon en op een Navidrome-server (Subsonic) naast elkaar, met voor elk een filter.
- **Sonos.** Kies een kamer in het apparatenpaneel en het nummer gaat daarheen; voeg kamers toe aan de groep, zet het volume, of neem het terug naar de telefoon.
- **Geen Spotify.** Geen naam, logo of bestanden van Spotify: een eigen app-icoon, eigen iconen en getekende voorbeeldhoezen.

## Mac

De Mac-app staat in [mac/](mac/README.nl.md): dezelfde look, dezelfde Navidrome-bibliotheek, Sonos en je telefoon als speler op afstand. Download `SpotCopy-v<versie>-macOS.zip` bij de nieuwste release *SpotCopy for Mac* op de [releasepagina](https://github.com/Marukiee/SpotCopy/releases); daarna werkt hij zichzelf bij. Mac-releases hebben de tag `mac-v<versie>`.

## Installeren

Er is nog geen release. Bouw zelf een debug-APK (zie hieronder) en zet hem erop met `adb install`. Geef bij de eerste start toegang tot muziek, zodat SpotCopy ziet wat er op de telefoon staat.

## Bouwen

Je hebt JDK 21 nodig en de Android SDK met platform 37.

```bash
./gradlew :app:assembleDebug
```

Spotify-nummers spelen op de telefoon via de Spotify-app, met Spotify's App Remote SDK. Dat bestand is van Spotify en staat niet in deze repository; haal het een keer op (gecontroleerd met een checksum) voordat je bouwt:

```bash
sh tools/fetch_spotify_sdk.sh
```

Zonder dat bestand werkt een debug-build gewoon, alleen spelen Spotify-nummers dan niet op de telefoon; een release-build stopt en zegt waarom.

De APK komt in `app/build/outputs/apk/debug/`. Wil je hem op een emulator proberen zonder echte muziek, lees dan [docs/SAMPLE.md](docs/SAMPLE.md). Wat er nog komt staat in [docs/ROADMAP.md](docs/ROADMAP.md).

## Licentie

AGPL-3.0, zie [LICENSE](LICENSE). Het lettertype is Figtree onder de SIL Open Font License 1.1, zie [docs/licenses](docs/licenses). Gemaakt door Mark Maakt Media.
