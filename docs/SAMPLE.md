# Sample music for an emulator

The repository has no real music. To try SpotCopy on an emulator, make a small made up library:

```bash
python3 tools/sample_covers.py   # draws the covers and writes tools/sample/albums.json (already in git)
python3 tools/sample_music.py    # turns them into short MP3 files in build/sample-music (not in git)
adb push build/sample-music/phone/. /sdcard/Music/SpotCopy/
```

Android indexes the files within a few seconds; SpotCopy then shows them under On this phone. The files have
titles, artists, albums, years, genres, track numbers and covers inside, like real music.

The albums marked as on Navidrome land in `build/sample-music/server`. `tools/fake_navidrome.py` serves those as a
pretend Navidrome server on your computer, so the login and streaming can be tried without a real server:

```bash
python3 tools/fake_navidrome.py        # http://127.0.0.1:4533, user "sample", password "sample"
python3 tools/fake_navidrome.py 4590   # or on another port when 4533 is taken
```

On an emulator the server is at `10.0.2.2:4533`.

For Sonos there are two pretend speakers, Living Room and Kitchen:

```bash
python3 tools/fake_sonos.py           # ports 1400 and 1401; the emulator sees them at 10.0.2.2
adb forward tcp:48765 tcp:48765       # so the pretend speaker can fetch songs from the emulator
```

Add one in Settings, Sonos, Add a speaker by address: `10.0.2.2:1400`. Real speakers are found by themselves on the Wi-Fi.

For PixelPlayer's remote player (another phone that plays the queue, reached over Bluetooth) there is a pretend
phone that speaks the same language over TCP. It finds each song in `build/sample-music/phone` the way PixelPlayer
does: by the end of the path, then by title and artist.

```bash
python3 tools/fake_remote_player.py   # port 5590, commands on port 5591
echo "10.0.2.2:5590 Xperia" > remote_hosts.txt
adb push remote_hosts.txt /sdcard/Android/data/nl.markmaaktmedia.spotcopy/files/
```

Open Connect: the pretend phone shows up as a row. While it plays, `echo away | nc 127.0.0.1 5591` takes it out of
reach (it plays on) and `echo back | nc 127.0.0.1 5591` brings it back; `bye`, `foreign`, `next` and `pause` act as
if done on the phone itself. `--hide <text>` leaves songs out, `--tags-only` finds songs by their tags only.

For Spotify there is a pretend Web API (logging in and searching, with made-up short songs) and, in a debug build, a
pretend Spotify app that "plays" by the clock, so the hand-over between your own songs and Spotify songs can be tried
without a Spotify account:

```bash
python3 tools/fake_spotify.py         # port 4555; the emulator sees it at 10.0.2.2:4555
adb shell am start -n nl.markmaaktmedia.spotcopy/.MainActivity --es spotifybase http://10.0.2.2:4555 --es spotifyfake on
```

Paste any Client ID in Settings, Account, Spotify, and log in: the pretend login page sends straight back. Then
`--es spotifymix <search>` plays the Spotify songs found between songs of the phone (`only:<search>` for the Spotify
songs alone), `--es spotifyfakecmd pause|resume|next|lag|lost` acts as if done in the Spotify app, and
`--es spotifyfake missing` pretends the Spotify app isn't there. What the pretend app is told shows in
`adb logcat -s SpotifyFake`.
