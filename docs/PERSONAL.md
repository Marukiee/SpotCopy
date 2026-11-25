# Your own music in the design build

Until the real sources are in, the app shows a fixed library. Two sets can supply it:

- `app/src/sample`: made up artists with drawn covers, in git. Rebuild it with `python3 tools/sample_covers.py`.
- `app/src/personal`: your own covers and titles, git-ignored, so they never end up in the repository.

The build uses `app/src/personal` when that folder exists, and the sample set otherwise. Force the sample set with:

```bash
./gradlew -Psample :app:assembleDebug
```

A personal set has the same shape as the sample set:

- `java/nl/markmaaktmedia/spotcopy/Albums.kt` with `val ALBUMS: List<Album>`
- `java/nl/markmaaktmedia/spotcopy/Picks.kt` with `object Picks` (what goes where on Home, in Your Library and on Search)
- `res/drawable-nodpi/cover_*.jpg`

Copy the two Kotlin files from `app/src/sample`, put your own albums and picks in them, and add the covers. A script that reads a music folder can write `Albums.kt` and the covers for you; keep it in `app/src/personal` too.
