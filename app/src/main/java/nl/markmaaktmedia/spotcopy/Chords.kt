package nl.markmaaktmedia.spotcopy

/*
 * Chord sheets: ChordPro in and out, chord names moved by half tones, and Ultimate Guitar's sheets turned into ChordPro.
 * The same rules as the Mac app (mac/Sources/PixelPlayerKit/Chords.swift), so a sheet reads the same on both.
 * Plain Kotlin without Android, so the unit tests run on the computer.
 */

/** A song's chords: lines of words with the chord names where they are played, plus the capo and key they are written for. */
data class ChordSheet(
    val title: String? = null,
    val artist: String? = null,
    /** The album and length (seconds) of the song it was saved for, so it is found again among several of the same name. */
    val album: String? = null,
    val duration: Int? = null,
    val key: String? = null,
    /** The capo the chords are written for (Ultimate Guitar's "Capo: 2nd fret"), 0 without one. */
    val capo: Int = 0,
    val lines: List<ChordLine>,
) {
    /**
     * Every chord once, in the order they first come. A no-chord mark such as [N.C.] or [x2] is not one of the song's
     * chords (Mark, 2026-12-05), though the sheet still shows it over the words.
     */
    val chords: List<String> get() = lines.flatMap { it.chords }.filterNot(UltimateGuitar::isNoise).distinct()

    /** No chords at all: nothing to show. */
    val isEmpty: Boolean get() = lines.none { it.chords.isNotEmpty() }

    /** The chords moved by a number of half tones, spelled for the key they end up in. Zero leaves them as written. */
    fun transposed(semitones: Int): ChordSheet {
        val shift = ((semitones % 12) + 12) % 12
        if (shift == 0) return this
        val home = key ?: chords.firstOrNull() ?: "C"
        val flats = Chord.prefersFlats(Chord.transpose(home, shift, null))
        return copy(
            key = key?.let { Chord.transpose(it, shift, flats) },
            lines = lines.map { line -> line.copy(parts = line.parts.map { p -> p.copy(chord = p.chord?.let { Chord.transpose(it, shift, flats) }) }) },
        )
    }

    /** The chords to play with a capo and a transposition of the sound; with the sheet's own capo and no transposition, as written. */
    fun shapes(capo: Int, transpose: Int): ChordSheet = transposed(this.capo + transpose - capo)

    /** Every chord as its plain chord (Ultimate Guitar's Simplify): Cmaj7 C, Am7 Am, Dsus4 D, G/B G. See [Chord.simplify]. */
    fun simplified(): ChordSheet = copy(lines = lines.map { line -> line.copy(parts = line.parts.map { p -> p.copy(chord = p.chord?.let(Chord::simplify)) }) })
}

enum class ChordKind { Words, Chords, Section, Tab, Blank }

/** A piece of a line: the chord played at its start (if any) and the words up to the next chord. */
data class ChordPart(val chord: String? = null, val text: String)

/**
 * For each chord of a line in order, whether it is the same as the one right before it: then it is shown only once (Mark,
 * 2026-12-26: "daar staan veel te veel akkoorden, 1 keer is goed"). Compared as shown, after Simplify and Transpose; a new
 * line starts afresh. Only how it is shown: the sheet and its times stay as written.
 */
fun repeated(chords: List<String>): List<Boolean> = chords.indices.map { it > 0 && chords[it] == chords[it - 1] }

data class ChordLine(val kind: ChordKind, val parts: List<ChordPart>) {
    /** The words without the chords; for a part's name or a tab line, its text. */
    val text: String get() = parts.joinToString("") { it.text }
    val chords: List<String> get() = parts.mapNotNull { it.chord }
    /**
     * Per part, whether its chord is not shown: the same as the chord before it on this line (see [repeated]). In a line of
     * only chords it stays when something stands between them: a bar line, N.C., x2.
     */
    val repeated: List<Boolean> get() {
        var last: String? = null
        var between = false
        return parts.map { p ->
            val chord = p.chord
            val hide = chord != null && chord == last && (kind != ChordKind.Chords || !between)
            if (chord != null) { last = chord; between = false }
            if (p.text.isNotBlank()) between = true
            hide
        }
    }

    /** A line of chords played more than once: "×2" (from "x2", "(x3)", "2x", "×2"), else null. A bare number isn't one. */
    val repeat: String? get() = if (kind != ChordKind.Chords) null else parts.firstNotNullOfOrNull { p ->
        repeatPattern.find(p.text)?.let { m -> "\u00D7" + (m.groupValues[1].ifEmpty { m.groupValues[2] }) }
    }

    companion object {
        private val repeatPattern = Regex("""(?i)\(?\s*[x\u00D7]\s*(\d+)\s*\)?|\(?\s*(\d+)\s*[x\u00D7]\s*\)?""")
        private val markPattern = Regex("""(?i)^(\s|\|{1,2}|/|-|\.|n\.?c\.?|\(n\.?c\.?\)|\(?\s*[x\u00D7]\s*\d+\s*\)?|\(?\s*\d+\s*[x\u00D7]\s*\)?)*$""")

        /** Text between chords that is only repeats, bar lines and N.C.: not words. */
        fun onlyMarks(text: String) = markPattern.matches(text)

        fun words(vararg parts: ChordPart) = ChordLine(ChordKind.Words, parts.toList())
        fun section(name: String) = ChordLine(ChordKind.Section, listOf(ChordPart(text = name)))
        val blank = ChordLine(ChordKind.Blank, emptyList())
    }
}

/** Chord names: which they are, and moving them by half tones. */
object Chord {
    private val sharps = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val flats = listOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
    /** How most chord sheets spell the black keys when the key says nothing. */
    private val usual = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val letters = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)
    private val pattern = Regex(
        "^[A-G](#|b|♯|♭)?(maj|min|m|M|dim|aug|sus|add|°|ø|\\+|-)?[0-9]{0,2}((maj|sus|add|b|#|\\+|-)?[0-9]{1,2})*(\\([^)]*\\))?(/[A-G](#|b|♯|♭)?)?$",
    )

    /** A chord name such as G, Em7, Cadd9, D/F#, Bbmaj7, F#m7b5 or Asus2. Words such as "Bad" or "Do" are not. */
    fun isChord(token: String): Boolean = pattern.matches(token)

    /** The root note's place in the octave (C is 0) and how many characters it takes. */
    internal fun note(text: String): Pair<Int, Int>? {
        val base = text.firstOrNull()?.let { letters[it] } ?: return null
        return when (text.getOrNull(1)) {
            '#', '♯' -> (base + 1) % 12 to 2
            'b', '♭' -> (base + 11) % 12 to 2
            else -> base to 1
        }
    }

    /**
     * The plain chord a chord comes down to, as Ultimate Guitar's Simplify: its root, minor when the chord is minor (also
     * half-diminished and diminished, the nearest of the easy chords), else major. Sevenths, sixths, added notes, sus, power
     * chords and the bass note go: Cmaj7 C, Am7 Am, Dsus4 D, Gadd9 G, E5 E, G/B G, F#m7b5 F#m, Bdim Bm, Caug C, Am/G Am.
     * Anything that isn't a chord (N.C., x2) stays as it is.
     */
    fun simplify(chord: String): String {
        val root = note(chord) ?: return chord
        if (!isChord(chord)) return chord
        val name = chord.take(root.second)
        val quality = chord.drop(root.second).substringBefore('/')
        val minor = when {
            quality.startsWith("maj") || quality.startsWith("M") -> false
            quality.startsWith("min") || quality.startsWith("m") || quality.startsWith("-") -> true
            quality.startsWith("dim") || quality.startsWith("°") || quality.startsWith("ø") -> true
            else -> false
        }
        return name + if (minor) "m" else ""
    }

    /** The chord moved by half tones. [flats]: true flats, false sharps, null the usual mix. Anything else (N.C., x2) stays. */
    fun transpose(chord: String, semitones: Int, flats: Boolean?): String {
        val shift = ((semitones % 12) + 12) % 12
        val root = note(chord)
        if (shift == 0 || root == null) return chord
        val names = when (flats) { true -> this.flats; false -> sharps; null -> usual }
        var rest = chord.drop(root.second)
        var bass = ""
        val slash = rest.lastIndexOf('/')
        if (slash >= 0) {
            val after = rest.substring(slash + 1)
            val low = note(after)
            if (low != null && after.length == low.second) {
                bass = "/" + names[(low.first + shift) % 12]
                rest = rest.substring(0, slash)
            }
        }
        return names[(root.first + shift) % 12] + rest + bass
    }

    /** Flat keys (F, Bb, Eb ... and Dm, Gm, Cm ...) are written with flats, sharp keys with sharps, C and Am with the usual mix. */
    fun prefersFlats(key: String): Boolean? {
        val root = note(key) ?: return null
        val tail = key.drop(root.second)
        val minor = tail.startsWith("m") && !tail.startsWith("maj")
        val major = if (minor) (root.first + 3) % 12 else root.first
        if (major == 0) return null
        if (major in listOf(5, 10, 3, 8, 1, 6)) return !key.contains('#')
        return false
    }
}

/** ChordPro, the text format of chord sheets: chord names in square brackets in the line, directives in braces. */
object ChordPro {
    fun parse(text: String): ChordSheet {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var duration: Int? = null
        var key: String? = null
        var capo = 0
        val lines = mutableListOf<ChordLine>()
        var inTab = false
        for (raw in text.replace("﻿", "").replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val row = raw.replace("\t", "    ")
            val trimmed = row.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                val inner = trimmed.substring(1, trimmed.length - 1)
                val cut = inner.indexOfFirst { it == ':' || it == ' ' }
                val name = (if (cut >= 0) inner.substring(0, cut) else inner).lowercase()
                val value = if (cut >= 0) inner.substring(cut + 1).trim() else ""
                when (name) {
                    "title", "t" -> title = value.ifEmpty { null }
                    "artist", "subtitle", "st" -> if (artist == null && value.isNotEmpty()) artist = value
                    "album" -> album = value.ifEmpty { null }
                    "duration" -> {
                        // Seconds, or minutes and seconds.
                        val parts = value.split(':').mapNotNull { it.trim().toIntOrNull() }
                        duration = if (parts.size == 2) parts[0] * 60 + parts[1] else parts.firstOrNull()
                    }
                    "key", "k" -> key = value.ifEmpty { null }
                    "capo" -> capo = value.filter { it.isDigit() }.toIntOrNull() ?: 0
                    "comment", "c", "ci", "comment_italic", "cb", "comment_box", "highlight" -> if (value.isNotEmpty()) lines += ChordLine.section(value)
                    "start_of_chorus", "soc" -> lines += ChordLine.section(value.ifEmpty { "Chorus" })
                    "start_of_verse", "sov", "start_of_bridge", "sob", "start_of_part" ->
                        if (value.isNotEmpty()) lines += ChordLine.section(value) else if (name == "start_of_bridge" || name == "sob") lines += ChordLine.section("Bridge")
                    "start_of_tab", "sot" -> { if (value.isNotEmpty()) lines += ChordLine.section(value); inTab = true }
                    "end_of_tab", "eot" -> inTab = false
                }
                continue
            }
            if (inTab) {
                if (trimmed.isNotEmpty()) lines += ChordLine(ChordKind.Tab, listOf(ChordPart(text = row.trimEnd())))
                continue
            }
            if (trimmed.startsWith("#")) continue
            if (trimmed.isEmpty()) {
                if (lines.isNotEmpty() && lines.last().kind != ChordKind.Blank) lines += ChordLine.blank
                continue
            }
            lines += line(trimmed)
        }
        while (lines.lastOrNull()?.kind == ChordKind.Blank) lines.removeAt(lines.size - 1)
        while (lines.firstOrNull()?.kind == ChordKind.Blank) lines.removeAt(0)
        return ChordSheet(title, artist, album, duration, key, capo, lines)
    }

    /** One line of words with chords in square brackets. */
    fun line(text: String): ChordLine {
        val parts = mutableListOf<ChordPart>()
        var chord: String? = null
        val words = StringBuilder()
        var i = 0
        while (i < text.length) {
            val open = text.indexOf('[', i)
            val close = if (open >= 0) text.indexOf(']', open) else -1
            if (open < 0 || close < 0) { words.append(text, i, text.length); break }
            words.append(text, i, open)
            if (chord != null || words.isNotEmpty()) parts += ChordPart(chord, words.toString())
            chord = text.substring(open + 1, close).trim().ifEmpty { null }
            words.clear()
            i = close + 1
        }
        if (chord != null || words.isNotEmpty()) parts += ChordPart(chord, words.toString())
        // Repeats ("x2", "(x3)", "2x", "×2"), bar lines and N.C. between the chords keep it a line of chords (Mark: "x2" stood
        // big on a line of its own).
        val hasWords = parts.any { it.text.isNotBlank() && !ChordLine.onlyMarks(it.text) }
        return ChordLine(if (hasWords) ChordKind.Words else ChordKind.Chords, parts)
    }

    /** The sheet as ChordPro text, as the chords library keeps it. */
    fun format(sheet: ChordSheet): String {
        val out = mutableListOf<String>()
        sheet.title?.let { out += "{title: $it}" }
        sheet.artist?.let { out += "{artist: $it}" }
        sheet.album?.let { out += "{album: $it}" }
        sheet.duration?.let { out += "{duration: ${it / 60}:${(it % 60).toString().padStart(2, '0')}}" }
        sheet.key?.let { out += "{key: $it}" }
        if (sheet.capo > 0) out += "{capo: ${sheet.capo}}"
        if (out.isNotEmpty()) out += ""
        var inTab = false
        for (line in sheet.lines) {
            if (line.kind == ChordKind.Tab && !inTab) { out += "{start_of_tab}"; inTab = true }
            if (line.kind != ChordKind.Tab && inTab) { out += "{end_of_tab}"; inTab = false }
            out += when (line.kind) {
                ChordKind.Blank -> ""
                ChordKind.Section -> "{comment: ${line.text}}"
                ChordKind.Tab -> line.text
                else -> line.parts.joinToString("") { (it.chord?.let { c -> "[$c]" } ?: "") + it.text }
            }
        }
        if (inTab) out += "{end_of_tab}"
        return out.joinToString("\n") + "\n"
    }
}

/**
 * Chord sheets as Ultimate Guitar shows them: chords on a line of their own over the words, part names in square brackets,
 * and in its own markup `[ch]G[/ch]` and `[tab]...[/tab]`. Only reads text the user gives it.
 */
object UltimateGuitar {
    private data class Token(val name: String, val column: Int)

    fun sheet(text: String): ChordSheet {
        var title: String? = null
        var artist: String? = null
        var key: String? = null
        var capo = 0
        val lines = mutableListOf<ChordLine>()
        val rows = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map(::clean)
        var started = false
        var i = 0
        while (i < rows.size) {
            val row = rows[i]
            val trimmed = row.trim()
            i++
            if (trimmed.isEmpty()) {
                if (lines.isNotEmpty() && lines.last().kind != ChordKind.Blank) lines += ChordLine.blank
                continue
            }
            capo(trimmed)?.let { capo = it; continue }
            key(trimmed)?.let { key = it; continue }
            if (Regex("^(tuning|tempo|bpm|difficulty|author|strumming)\\b", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) continue
            if (!started) titleLine(trimmed)?.let { title = it.first; artist = it.second; continue }
            section(trimmed)?.let { started = true; lines += ChordLine.section(it); continue }
            started = true
            if (isTab(trimmed)) { lines += ChordLine(ChordKind.Tab, listOf(ChordPart(text = row.trimEnd()))); continue }
            val chords = chordLine(row)
            if (chords != null) {
                val next = rows.getOrNull(i)
                if (next != null && next.isNotBlank() && chordLine(next) == null && section(next.trim()) == null && !isTab(next.trim())) {
                    lines += merge(chords.filter { Chord.isChord(it.name) }, next)
                    i++
                } else {
                    lines += ChordLine(ChordKind.Chords, chords.mapIndexed { n, t ->
                        if (Chord.isChord(t.name)) ChordPart(t.name, if (n == chords.size - 1) "" else " ") else ChordPart(text = t.name + " ")
                    })
                }
                continue
            }
            lines += ChordLine.words(ChordPart(text = trimmed))
        }
        while (lines.lastOrNull()?.kind == ChordKind.Blank) lines.removeAt(lines.size - 1)
        while (lines.firstOrNull()?.kind == ChordKind.Blank) lines.removeAt(0)
        return ChordSheet(title, artist, key = key, capo = capo, lines = lines)
    }

    /** Without UG's markup, tabs and no-break spaces as spaces, so the columns line up as on the page. */
    private fun clean(row: String) = row.replace("[ch]", "").replace("[/ch]", "").replace("[tab]", "").replace("[/tab]", "")
        .replace(' ', ' ').replace("\t", "    ")

    /** "Capo: 2nd fret", "Capo 3", "capo on 4", "Capo: no capo". */
    /** The capo a line of a copied page names, or null when it isn't a capo line (for Edit chords' Capo). */
    fun capoOf(line: String): Int? = capo(line)

    private fun capo(line: String): Int? {
        if (!Regex("^capo\\b", RegexOption.IGNORE_CASE).containsMatchIn(line)) return null
        return Regex("[0-9]+").find(line)?.value?.toIntOrNull()?.coerceAtMost(12) ?: 0
    }

    private fun key(line: String): String? =
        if (Regex("^key\\s*:\\s*[A-G](#|b)?m?\\s*$", RegexOption.IGNORE_CASE).matches(line)) line.substringAfterLast(':').trim() else null

    /** "Blue Hour Chords by Odile Brandt" at the top of a copied page. */
    private fun titleLine(line: String): Pair<String, String>? {
        val m = Regex("^(.+?)\\s+(chords|tab|tabs|ukulele chords)\\s+by\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(line) ?: return null
        return m.groupValues[1] to m.groupValues[3]
    }

    /** A part's name: "[Verse 1]", "[Chorus]", or "Chorus:" on a line of its own. */
    private fun section(line: String): String? {
        if (line.startsWith("[") && line.endsWith("]") && line.length > 2) {
            val name = line.substring(1, line.length - 1).trim()
            return if (name.isEmpty() || Chord.isChord(name)) null else name
        }
        val parts = "intro|verse|pre-chorus|prechorus|chorus|refrain|bridge|outro|solo|interlude|instrumental|hook|coda|ending|break"
        if (Regex("^($parts)( ?[0-9]+)?( ?\\(.*\\))?:?$", RegexOption.IGNORE_CASE).matches(line)) return line.removeSuffix(":")
        return null
    }

    /** Tablature: `e|-----0---3--|` and its like, mostly dashes and fret numbers. */
    private fun isTab(line: String): Boolean {
        val dashes = line.count { it == '-' }
        if (dashes < 4 || !(line.contains('|') || Regex("^[eBGDAEbgda]\\s*[|:]").containsMatchIn(line))) return false
        val tabby = line.count { "-|0123456789hpbrsx~/\\().*: ".contains(it) }
        return tabby >= line.length * 0.75
    }

    /** The chords of a line that holds only chords (and bars, repeats, N.C.), each with its column; null for other lines. */
    private fun chordLine(line: String): List<Token>? {
        val tokens = Regex("\\S+").findAll(line).map { Token(it.value, it.range.first) }.toList()
        if (tokens.isEmpty()) return null
        var chords = 0
        for (t in tokens) {
            val bare = t.name.trim('(', ')')
            if (Chord.isChord(t.name) || Chord.isChord(bare)) { chords++; continue }
            if (isNoise(t.name)) continue
            return null
        }
        if (chords == 0) return null
        return tokens.map { t ->
            val bare = t.name.trim('(', ')')
            if (Chord.isChord(bare) && !Chord.isChord(t.name)) Token(bare, t.column + if (t.name.startsWith("(")) 1 else 0) else t
        }
    }

    /** What may stand between chords on a chord line: bars, repeats ("x2", "2x"), "N.C.", arrows and dots. */
    internal fun isNoise(token: String): Boolean {
        val lower = token.lowercase()
        if (lower in setOf("|", "||", "/", "//", "-", "--", "%", "n.c.", "nc", "n.c", "...", "..", ">", "->", "(", ")", "*")) return true
        return Regex("^\\(?(x|×)?[0-9]+(x|×)?\\)?$").matches(lower) || Regex("^[|/.:-]+$").matches(lower)
    }

    /** Chords over a line of words, put in at their columns. A chord past the end of the words comes after them. */
    private fun merge(chords: List<Token>, words: String): ChordLine {
        val chars = words.trimEnd()
        val indent = chars.takeWhile { it == ' ' }.length
        val parts = mutableListOf<ChordPart>()
        // A chord one column off, on the space before a word, belongs to that word.
        val sorted = chords.sortedBy { it.column }.toMutableList()
        for (n in sorted.indices) {
            var column = sorted[n].column
            while (column < chars.length && chars[column] == ' ' && column + 1 < chars.length && (n + 1 == sorted.size || column + 1 < sorted[n + 1].column)) column++
            sorted[n] = sorted[n].copy(column = column)
        }
        val firstColumn = sorted.firstOrNull()?.let { minOf(it.column, chars.length) } ?: chars.length
        if (firstColumn > indent) parts += ChordPart(text = chars.substring(indent, firstColumn))
        sorted.forEachIndexed { n, chord ->
            val from = maxOf(minOf(chord.column, chars.length), indent)
            val to = if (n + 1 < sorted.size) maxOf(minOf(sorted[n + 1].column, chars.length), from) else chars.length
            var text = chars.substring(from, to)
            if (text.isEmpty() && n + 1 < sorted.size) text = " "
            parts += ChordPart(chord.name, text)
        }
        return ChordLine(ChordKind.Words, parts)
    }
}

/** Chords as the user hands them over, in whichever form: ChordPro, or a sheet from Ultimate Guitar (copied or with its markup). */
object ChordText {
    private val inline = Regex("\\[([A-G][^\\]\\s]*)\\][^\\s\\[]")

    fun isChordPro(text: String): Boolean = !(text.contains("[ch]") || text.contains("[tab]")) && text.lines().any { row ->
        val line = row.trim()
        (line.startsWith("{") && line.endsWith("}")) || inline.find(line)?.let { Chord.isChord(it.groupValues[1]) } == true
    }

    fun sheet(text: String): ChordSheet = if (isChordPro(text)) ChordPro.parse(text) else UltimateGuitar.sheet(text)

    /**
     * The text with the capo the chords are written for set to [capo] (Edit chords' Capo, Mark 2026-12-02), so saving keeps
     * it: ChordPro gets "{capo: N}" after its head lines, a page from Ultimate Guitar "Capo: N" at the top; an existing capo
     * line is changed; 0 takes it away. The same as the Mac (ChordText.settingCapo).
     */
    fun settingCapo(capo: Int, text: String): String {
        val lines = text.split("\n").toMutableList()
        val chordPro = isChordPro(text)
        fun isCapoLine(line: String): Boolean {
            val t = line.trim()
            if (Regex("^\\{\\s*capo\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(t)) return true
            return !chordPro && UltimateGuitar.capoOf(t) != null
        }
        val at = lines.indexOfFirst(::isCapoLine)
        if (at >= 0) {
            if (capo > 0) lines[at] = if (chordPro) "{capo: $capo}" else "Capo: $capo" else lines.removeAt(at)
            return lines.joinToString("\n")
        }
        if (capo <= 0) return text
        if (chordPro) {
            var i = 0
            while (i < lines.size) {
                val l = lines[i].trim().lowercase()
                if (!l.startsWith("{") || l.startsWith("{comment") || l.startsWith("{c:") || l.startsWith("{start_of") || l.startsWith("{so")) break
                i++
            }
            lines.add(i, "{capo: $capo}")
        } else lines.add(0, "Capo: $capo")
        return lines.joinToString("\n")
    }
}

/** Accents left over after splitting letters from them; made once, as building it costs more than using it. */
val MARKS = Regex("\\p{M}")

/** Lowercase, no accents, no apostrophes, every run of other signs one space: the Mac's TextMatch.fold. */
fun foldWords(text: String): List<String> {
    val replacements = mapOf('ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ß' to "ss", 'ł' to "l", 'đ' to "d", 'ð' to "d", 'þ' to "th", 'ı' to "i")
    val stripped = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(MARKS, "")
    val out = StringBuilder()
    for (c in stripped) {
        if (c in "'`´‘’ʼ") continue
        out.append(replacements[c] ?: if (c.isLetterOrDigit()) c.toString() else " ")
    }
    return out.split(' ').filter { it.isNotEmpty() }
}
