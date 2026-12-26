package nl.markmaaktmedia.spotcopy

/*
 * The chords library without Android: which sheet belongs to which song, file names, and reading files from an export.
 * The same rules as the Mac (ChordLibrary.swift). Where the files live (the app's folder or one picked by the user, such
 * as a Syncthing folder) is ChordFolder's business.
 */

/** What the chords library compares of a song: title, artist, album and length. */
data class SongKey(val title: String, val artist: String, val album: String = "", val durationMs: Long = 0)

/** A sheet in the library: the file it came from ([ref], a path or a document uri) and what it says. */
/**
 * One sheet in the chords folder. auto: made by the chord tool (tools/akkoorden-herkennen), its first line
 * "# automatisch gemaakt" until approved; such a sheet shows with the song but stays out of Songs with chords.
 */
data class ChordEntry(val name: String, val ref: String, val sheet: ChordSheet, val auto: Boolean = false) {
    companion object {
        const val AUTO_MARK = "# automatisch gemaakt"
        fun isAuto(text: String) = text.removePrefix("\uFEFF").startsWith(AUTO_MARK)
    }
}

/** The Mac's TextMatch rules, for titles and artists. */
object Names {
    /** Lowercase, no accents, no apostrophes, every run of other signs one space. */
    fun fold(text: String) = foldWords(text).joinToString(" ")

    /** Like fold, but without anything in brackets and without "feat." and what follows. */
    fun loose(text: String): String {
        var value = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(MARKS, "")
        for ((open, close) in listOf('(' to ')', '[' to ']', '{' to '}')) {
            while (true) {
                val start = value.indexOf(open)
                val end = if (start >= 0) value.indexOf(close, start) else -1
                if (start < 0 || end < 0) break
                value = value.removeRange(start, end + 1)
            }
        }
        val words = value.split(' ').filter { it.isNotEmpty() }
        val cut = words.indexOfFirst { it in setOf("feat", "feat.", "ft", "ft.", "featuring") }
        if (cut >= 0) value = words.take(cut).joinToString(" ")
        return value.map { if ((it in 'a'..'z') || (it in '0'..'9') || it == ' ') it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Both filled in, and equal or one inside the other. */
    fun contains(a: String, b: String) = a.isNotEmpty() && b.isNotEmpty() && (a == b || a.contains(b) || b.contains(a))
}

/**
 * Which sheet belongs to which song: by title and artist, compared loosely (case, accents, signs, "(Live)" and "feat."
 * left out, one letter difference allowed), then the same album and the nearest length among several.
 */
object ChordMatch {
    fun sheet(song: SongKey, entries: List<ChordEntry>): ChordEntry? {
        val ranked = entries.mapNotNull { e -> rank(e.sheet.title.orEmpty(), e.sheet.artist.orEmpty(), song)?.let { e to it } }
        val best = ranked.minOfOrNull { it.second } ?: return null
        val pool = ranked.filter { it.second == best }.map { it.first }
        val album = Names.fold(song.album)
        val finalists = pool.filter { Names.fold(it.sheet.album.orEmpty()) == album }.ifEmpty { pool }
        return finalists.minByOrNull { kotlin.math.abs((it.sheet.duration ?: 0) * 1000L - song.durationMs) }
    }

    /** The song of the library a sheet goes with (for an import). */
    fun <T> song(title: String, artist: String, songs: List<T>, key: (T) -> SongKey): T? = SongIndex(songs, key).song(title, artist)

    /**
     * The library's songs with their titles and artists folded once, so an import of hundreds of files doesn't fold a
     * thousand songs again for every file.
     */
    class SongIndex<T>(songs: List<T>, key: (T) -> SongKey) {
        private class Prepared<T>(val song: T, val foldArtist: String, val looseArtist: String, val artistWords: List<String>, val titleWords: List<String>)
        private val items = songs.map { s -> val k = key(s); Prepared(s, Names.fold(k.artist), Names.loose(k.artist), foldWords(k.artist), foldWords(Names.loose(k.title))) }
        private val byFold = songs.indices.groupBy { Names.fold(key(songs[it]).title) }
        private val byLoose = songs.indices.groupBy { Names.loose(key(songs[it]).title) }

        /** The same title first, then without brackets and feat., then a letter or so different; the artist must match. */
        fun song(title: String, artist: String): T? {
            if (title.isEmpty()) return null
            val fold = Names.fold(artist); val loose = Names.loose(artist); val words = foldWords(artist)
            fun ok(p: Prepared<T>) = artist.isEmpty() || Names.contains(fold, p.foldArtist) || Names.contains(loose, p.looseArtist) || ChordTimeline.likeness(words, p.artistWords) >= 0.8
            byFold[Names.fold(title)]?.firstOrNull { ok(items[it]) }?.let { return items[it].song }
            val looseTitle = Names.loose(title)
            if (looseTitle.isNotEmpty()) byLoose[looseTitle]?.firstOrNull { ok(items[it]) }?.let { return items[it].song }
            val titleWords = foldWords(looseTitle)
            if (titleWords.isEmpty()) return null
            return items.firstOrNull { ok(it) && ChordTimeline.likeness(titleWords, it.titleWords) >= 0.85 }?.song
        }
    }

    /** 0 the same title, 1 the same without brackets and feat., 2 a letter or so different; null not this song. */
    fun rank(title: String, artist: String, song: SongKey): Int? {
        val artistOk = artist.isEmpty() ||
            Names.contains(Names.fold(artist), Names.fold(song.artist)) ||
            Names.contains(Names.loose(artist), Names.loose(song.artist)) ||
            ChordTimeline.likeness(foldWords(artist), foldWords(song.artist)) >= 0.8
        if (!artistOk || title.isEmpty()) return null
        if (Names.fold(title) == Names.fold(song.title)) return 0
        val loose = Names.loose(title)
        if (loose.isNotEmpty() && loose == Names.loose(song.title)) return 1
        val a = foldWords(Names.loose(title))
        if (a.isNotEmpty() && ChordTimeline.likeness(a, foldWords(Names.loose(song.title))) >= 0.85) return 2
        return null
    }

    /** The sheet as saved for a song: its title, artist, album and length written in, so a renamed file is still found. */
    fun forSong(sheet: ChordSheet, song: SongKey) = sheet.copy(
        title = song.title, artist = song.artist, album = song.album.ifEmpty { null },
        duration = if (song.durationMs > 0) (song.durationMs / 1000).toInt() else null,
    )

    /** "Artist, Title.cho", without the signs file systems refuse; a number added when the name is taken. */
    fun fileName(title: String, artist: String, taken: (String) -> Boolean = { false }): String {
        val base = listOf(artist, title).filter { it.isNotEmpty() }.joinToString(", ")
        val clean = base.map { if (it in "/\\:*?\"<>|" || it == '\n') ' ' else it }.joinToString("").trim()
        val stem = clean.ifEmpty { "Chords" }.take(120)
        var name = "$stem.cho"
        var n = 2
        while (taken(name)) { name = "$stem $n.cho"; n++ }
        return name
    }

    val extensions = setOf("cho", "chopro", "chordpro", "crd", "pro")
}

/**
 * Chord files handed over in one go (a folder of Ultimate Guitar exports): plain text as copied, ChordPro, or JSON as
 * export scripts write it. A file can hold one sheet or several (a JSON list).
 */
object ChordImport {
    /** [onlyLink]: a saved tab with a title and a link but not the chords themselves (what some export scripts give). */
    data class Found(val file: String, val title: String, val artist: String, val sheet: ChordSheet, val onlyLink: Boolean = false)

    val extensions = ChordMatch.extensions + setOf("txt", "json", "text")
    private val titleKeys = listOf("song_name", "songName", "title", "song", "name")
    private val artistKeys = listOf("artist_name", "artistName", "artist", "band_name", "band")
    private val contentKeys = listOf("content", "tab_view.wiki_tab.content", "wiki_tab.content", "tab.content", "chords", "text", "body", "tab", "lyrics")

    fun read(name: String, text: String): List<Found> {
        val stem = name.substringBeforeLast('.')
        val trimmed = text.trim()
        if (name.endsWith(".json", ignoreCase = true) || trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val items = runCatching {
                if (trimmed.startsWith("[")) org.json.JSONArray(trimmed).let { a -> List(a.length()) { a.opt(it) } } else listOf(org.json.JSONObject(trimmed))
            }.getOrNull()
            // org.json reads leniently ("[Verse]" is a list with one word), so only objects with chords in them count.
            val found = items.orEmpty().mapNotNull { item ->
                val o = item as? org.json.JSONObject ?: return@mapNotNull null
                val content = string(o, contentKeys) ?: return@mapNotNull string(o, titleKeys)?.let { t ->
                    Found(name, clean(t), string(o, artistKeys).orEmpty(), ChordSheet(lines = emptyList()), onlyLink = true)
                }
                var sheet = ChordText.sheet(content)
                number(o, "capo")?.let { if (sheet.capo == 0) sheet = sheet.copy(capo = it) }
                if (sheet.key == null) string(o, listOf("tonality_name", "tonality", "key"))?.takeIf { Chord.isChord(it) }?.let { sheet = sheet.copy(key = it) }
                val named = fromName(stem)
                Found(name, clean(string(o, titleKeys) ?: sheet.title ?: named.first), string(o, artistKeys) ?: sheet.artist ?: named.second, sheet)
            }
            if (found.isNotEmpty()) return found
        }
        val sheet = ChordText.sheet(text)
        val named = fromName(stem)
        return listOf(Found(name, clean(sheet.title ?: named.first), sheet.artist ?: named.second, sheet))
    }

    /** A value by key, also one level or two down ("tab_view.wiki_tab.content"). */
    private fun value(o: org.json.JSONObject, path: String): Any? {
        var current: Any? = o
        for (key in path.split('.')) current = (current as? org.json.JSONObject)?.opt(key)
        return current
    }

    private fun string(o: org.json.JSONObject, keys: List<String>): String? =
        keys.firstNotNullOfOrNull { k -> (value(o, k) as? String)?.takeIf { it.isNotBlank() } }

    private fun number(o: org.json.JSONObject, key: String): Int? = when (val v = value(o, key)) {
        is Number -> v.toInt()
        is String -> v.filter { it.isDigit() }.toIntOrNull()
        else -> null
    }

    /** "Artist - Title", "Title by Artist", or just the title. */
    fun fromName(stem: String): Pair<String, String> {
        val name = stem.replace('_', ' ')
        name.indexOf(" - ").takeIf { it >= 0 }?.let { return name.substring(it + 3) to name.substring(0, it) }
        Regex(" by ", RegexOption.IGNORE_CASE).find(name)?.let { return name.substring(0, it.range.first) to name.substring(it.range.last + 1) }
        return name to ""
    }

    /** Without "Chords", "Tab" or "(ver 2)" that chord sites add to a title. */
    fun clean(title: String): String {
        var text = title
        for (pattern in listOf("\\s*\\((chords|tab|tabs|ver(sion)?\\.? ?[0-9]+|acoustic chords)\\)\\s*$", "\\s+(chords|tab|tabs)\\s*$")) {
            text = text.replace(Regex(pattern, RegexOption.IGNORE_CASE), "")
        }
        return text.trim()
    }
}

/**
 * Old versions of the chord files: every time a file is saved over, removed or restored, its text from before goes into
 * `.versies/<file name without .cho>/<date and time>.cho` in the chords folder. The folder starts with a dot, so readers of
 * the chords folder pass it by, and Syncthing takes it along. At most [LIMIT] per song. The same rules as the Mac.
 */
object ChordVersions {
    const val FOLDER = ".versies"
    const val LIMIT = 100
    private fun format() = java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US)

    /** "2026-11-30 14.05.12.cho": local time, sortable, without signs file systems refuse. */
    fun name(ms: Long): String = format().format(java.util.Date(ms)) + ".cho"

    fun date(name: String): Long? = runCatching { format().parse(name.removeSuffix(".cho").take(19))?.time }.getOrNull()

    /** The second version within one second is "... 2.cho": its number, 1 without. */
    fun number(name: String): Int = name.removeSuffix(".cho").drop(19).trim().toIntOrNull() ?: 1

    /** Version file names, newest first; anything else left out. */
    fun newestFirst(names: List<String>): List<String> =
        names.filter { it.endsWith(".cho") && !it.startsWith(".") && date(it) != null }
            .sortedWith(compareByDescending<String> { date(it) }.thenByDescending { number(it) })

    /** A free name for a new version made at [ms]. */
    fun newName(ms: Long, taken: Set<String>): String {
        val base = name(ms)
        if (base !in taken) return base
        var n = 2
        while ("${base.removeSuffix(".cho")} $n.cho" in taken) n++
        return "${base.removeSuffix(".cho")} $n.cho"
    }

    /** The versions folder of a chord file: its name without the extension. */
    fun stem(fileName: String) = fileName.substringBeforeLast('.')
}

/**
 * Your own capo, transposition and Simplify per song, the same on every device: each device writes its own file
 * `.spotcopy/speelstand-<device>.json` in the chords folder and reads those of the others; per song the newest change wins.
 * One file per device, so Syncthing never has two devices writing the same file. The same as the Mac (PlayStates).
 */
object PlayStates {
    /**
     * [capo]: the capo you play with, null for the sheet's own; [changed]: when, in milliseconds since 1970; [simplify]:
     * the chords as their plain chords for this song (Mark, 2026-12-26: per song, not for all; off by default).
     */
    data class State(val capo: Int?, val transpose: Int, val changed: Long, val simplify: Boolean = false)

    const val FOLDER = ".spotcopy"
    const val PREFIX = "speelstand-"

    /** The key of a song: folded artist and title, "kestrel bay|night signal". */
    fun key(artist: String, title: String) = Names.fold(artist) + "|" + Names.fold(title)

    /** "speelstand-Pixel-7-3f2a9c.json": the device's name (only letters, digits and hyphens) and its own id. */
    fun fileName(device: String, id: String): String {
        val name = device.map { if (it.isLetterOrDigit()) it else '-' }.joinToString("").split('-').filter { it.isNotEmpty() }.joinToString("-")
        return PREFIX + name.ifEmpty { "device" }.take(40) + "-" + id + ".json"
    }

    /** {"device": "...", "songs": {"artist|title": {"capo": 2, "transpose": -1, "simplify": true, "changed": 1764500000000}}}; simplify only when on. */
    fun encode(states: Map<String, State>, device: String): String {
        val songs = org.json.JSONObject()
        for ((key, s) in states.toSortedMap()) songs.put(key, org.json.JSONObject().apply { s.capo?.let { put("capo", it) }; put("transpose", s.transpose); if (s.simplify) put("simplify", true); put("changed", s.changed) })
        return org.json.JSONObject().put("device", device).put("songs", songs).toString(2)
    }

    fun decode(text: String): Map<String, State> = runCatching {
        val songs = org.json.JSONObject(text).optJSONObject("songs") ?: return emptyMap()
        songs.keys().asSequence().mapNotNull { key ->
            val e = songs.optJSONObject(key) ?: return@mapNotNull null
            key to State(if (e.has("capo")) e.optInt("capo") else null, e.optInt("transpose", 0), e.optLong("changed", 0), e.optBoolean("simplify", false))
        }.toMap()
    }.getOrDefault(emptyMap())

    /** Per song the newest change of all devices; on the same moment, the one listed first. */
    fun merge(all: List<Map<String, State>>): Map<String, State> {
        val out = HashMap<String, State>()
        for (states in all) for ((key, s) in states) if (s.changed > (out[key]?.changed ?: Long.MIN_VALUE)) out[key] = s
        return out
    }
}
