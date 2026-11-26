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
