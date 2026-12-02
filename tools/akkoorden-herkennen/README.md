# akkoorden-herkennen

[Nederlands](README.nl.md)

Makes draft chord sheets (ChordPro) for songs in a local music library that have no sheet yet. SpotCopy for Android and
Mac and PixelPlayer read them from the shared chord folder like any other sheet.

How it works, per song:

1. Demucs (htdemucs) splits vocals from the band.
2. madmom finds beats, bars and the key.
3. BTC (ISMIR 2019) recognises major and minor chords on the band track, one chord per beat, changes preferred on beats
   1 and 3.
4. mlx-whisper times the sung words; synced lyrics come from LRCLIB; each chord change goes on the nearest word.
5. A second recogniser (Chord-CNN-LSTM) listens too. If the two agree on less than 70% of the song, no sheet is written.

Measured against 32 existing hand-made sheets the tool was not tuned on: the right chord about 64% of the time, the
change on exactly the right word 64%, on the right word or one off 85%. It is a draft to correct, not a finished sheet.

## Rules

- Only songs without a sheet (matched on title and artist, like the apps).
- Never overwrites a file. New files are named `Artist, Title (automatisch).cho`.
- First line is always `# automatisch gemaakt`; the apps skip lines starting with `#`.
- When a real sheet for the same song appears, the generated one is moved to `.versies/` and removed, but only if it
  is still exactly as written. A sheet that was edited or deleted by hand is left alone and never generated again.
- A file named `PAUZE` in the data folder stops all runs.

## Install

Everything lives in `~/Library/Application Support/akkoorden-herkennen` (scripts, Python environment, models, state,
reports), never in this repository. Model weights are not included here.

```bash
./installeer.sh --pip --btc PATH_TO_BTC --cnnlstm PATH_TO_CHORD_CNN_LSTM --muziek ~/Music --akkoorden PATH_TO_CHORD_FOLDER
```

`--van-venv PATH` copies an existing environment instead of downloading. Whisper large-v3-turbo (MLX) and htdemucs must
already be in the Hugging Face cache. After changing the scripts: `./installeer.sh --alleen-app`.

## Run

```bash
~/Library/Application\ Support/akkoorden-herkennen/venv/bin/python ~/Library/Application\ Support/akkoorden-herkennen/app/herken.py --max-minuten 120
```

`--proef DIR` writes to DIR instead, `--limiet N` stops after N songs, `--nakijken` only checks the generated sheets.
Each run writes a JSON report to `rapporten/`. It needs roughly 25 to 60 seconds per song on an M2 Max.

`--artiest A --titel T` makes a sheet for that one song on request (Generate chords in SpotCopy for Mac). The skip
lists don't count then, and lines `@@ {json}` report each step and how it ended: `geschreven` (with the file),
`onzeker`, `heeft_blad`, `geen_bestand`, `lengte`, `geheugen`, `pauze` or `fout`. Run from an app, it finds ffmpeg in
Homebrew by itself.

Licences: BTC and Chord-CNN-LSTM are MIT; the madmom models are for non-commercial use only.
