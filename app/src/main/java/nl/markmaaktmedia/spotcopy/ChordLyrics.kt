package nl.markmaaktmedia.spotcopy

/**
 * The chords laid on the lyrics' own lines, so switching chords on changes no word: room opens above the lines and the
 * chords appear in it, on the same word and letter as in the sheet (Mark, 2026-11-30: "zorg dat je nergens een duidelijke
 * overgang ziet"). Part names, lines of only chords, tab and sheet lines the lyrics don't have come as extra rows between
 * the lines. Which sheet line goes with which lyric line is [ChordTimeline]'s work; this only moves the chords across.
 * Plain Kotlin, tested on the computer.
 */
data class ChordLyrics(
    val lines: List<LineChords>,
    val tabChars: Int = 0,
    /**
     * The ♪ pauses (lyric lines without words) where the sheet plays a part of only chords or tab: an intro, a solo, an
     * instrumental. With chords on they make room, as that part already stands there (Mark, 2026-12-04: the note means the
     * instrumental part, so not the note and the chords too); with chords off the note stays.
     */
    val pauses: Set<Int> = emptySet(),
) {
    /**
     * A chord at a letter of a lyric line ([at] is its place in the line's text; the text's length means after its end).
     * [exact]: its word was found in the lyric line; otherwise it went with the nearest word that was.
     */
    data class Placed(val at: Int, val chord: String, val exact: Boolean = true)

    /** An extra row of the sheet between the lyric lines, with the time the sheet's timing gave it (null for part names). */
    data class Extra(val line: ChordLine, val ms: Long? = null, val from: Long? = null) {
        val kind get() = line.kind
        val text get() = line.text
        /** When it lights up: its own time, or [from], the start of the ♪ pause its part takes the place of (as the note did). */
        val lightsAt get() = from ?: ms
    }

    /** For one lyric line: extra rows before it, its chords, and (for the last line) extra rows after it. */
    data class LineChords(val before: List<Extra> = emptyList(), val chords: List<Placed> = emptyList(), val after: List<Extra> = emptyList()) {
        val isEmpty get() = before.isEmpty() && chords.isEmpty() && after.isEmpty()
    }

    operator fun get(i: Int): LineChords? = lines.getOrNull(i)

    companion object {
        /** Null when the sheet couldn't be laid along synced lyrics: then the sheet is shown on its own. */
        fun make(timeline: ChordTimeline, words: Words): ChordLyrics? {
            if (!timeline.synced || !words.synced || words.lines.isEmpty()) return null
            val lyric = words.lines
            val hasWords = lyric.map { foldWords(it.text).isNotEmpty() }
            val taken = BooleanArray(lyric.size)
            val sheetFor = Array(lyric.size) { mutableListOf<ChordLine>() }
            val before = Array(lyric.size) { mutableListOf<Extra>() }
            val pending = mutableListOf<Extra>()
            var last = -1
            fun lineAt(ms: Long): Int? = lyric.indices.firstOrNull { lyric[it].ms == ms && hasWords[it] && !taken[it] }
                ?: lyric.indices.firstOrNull { lyric[it].ms == ms && hasWords[it] }
            // The lyric lines that get a sheet line of their own; one that doesn't may share the sheet line before it.
            val owned = timeline.rows.filter { it.line.kind == ChordKind.Words && it.ms != null && !it.estimated }.mapNotNull { r -> lyric.indices.firstOrNull { lyric[it].ms == r.ms && hasWords[it] } }.toSet()
            /** The words a sheet line at lyric line [j] stands for: that line, and the next one when it shares the sheet line. */
            fun reach(j: Int): String {
                val next = (j + 1 until lyric.size).firstOrNull { hasWords[it] }?.takeIf { it !in owned }
                return if (next == null) lyric[j].text else lyric[j].text + " " + lyric[next].text
            }
            for (row in timeline.rows) {
                val line = row.line
                when {
                    line.kind == ChordKind.Blank -> {}
                    line.kind == ChordKind.Words && row.ms != null && !row.estimated -> {
                        val j = lineAt(row.ms)
                        if (j == null) { pending += Extra(line, row.ms); continue }
                        before[j] += pending
                        pending.clear()
                        sheetFor[j] += line
                        taken[j] = true
                        last = j
                    }
                    // A sheet line without a time of its own: the rest of the line before it (the sheet broke one lyric line in
                    // two), or a line only the sheet has, shown as an extra row.
                    line.kind == ChordKind.Words && last >= 0 && pending.isEmpty() && continues(sheetFor[last], line, reach(last)) -> sheetFor[last] += line
                    else -> pending += Extra(line, row.ms)
                }
            }
            // Tab has no time of its own: it plays with the chords of its part, or in the middle of the gap before the next
            // lyric line (an intro from the start), so it lights up in its turn too.
            fun timedTabs(list: List<Extra>, from: Long, to: Long?): List<Extra> {
                val start = list.mapNotNull { it.ms }.minOrNull() ?: if (to == null) from + 4_000 else if (from <= 0) 0 else (from + to) / 2
                return mergeTabs(list).map { if (it.kind == ChordKind.Tab && it.ms == null) it.copy(ms = start) else it }
            }
            val out = lyric.indices.map { i ->
                val previous = (i - 1 downTo 0).firstOrNull { hasWords[it] }
                LineChords(before = timedTabs(before[i], previous?.let { lyric[it].ms } ?: 0, lyric[i].ms))
            }.toMutableList()
            if (pending.isNotEmpty()) out[out.lastIndex] = out.last().copy(after = timedTabs(pending.toList(), lyric.last().ms, null))
            var j = 0
            while (j < lyric.size) {
                val sheet = sheetFor[j]
                if (sheet.isEmpty() || sheet.none { it.chords.isNotEmpty() }) { j++; continue }
                // One sheet line for two lyric lines: the next line with words that got no sheet line of its own shares it.
                val next = (j + 1 until lyric.size).firstOrNull { hasWords[it] }?.takeIf { sheetFor[it].isEmpty() && !taken[it] }
                val targets = listOfNotNull(j, next)
                val placed = place(sheet, targets.map { lyric[it].text })
                targets.forEachIndexed { n, t -> out[t] = out[t].copy(chords = placed[n]) }
                j = (next ?: j) + 1
            }
            val tabChars = timeline.rows.filter { it.line.kind == ChordKind.Tab }.maxOfOrNull { it.line.text.trimEnd().length } ?: 0
            return ChordLyrics(out, tabChars, pauses(out, lyric.map { it.ms }, hasWords))
        }

        /**
         * The ♪ pauses the sheet plays a part of only chords or tab in. That part already stands before the next line with
         * words (or after the pause, when it ends the song), so the note makes room and the next line moves into its place.
         * The first row of chords or tab of the part lights up from the start of the pause, as the note did (its own time
         * was only guessed and often falls on or before the pause's, and then nothing would light up during the pause).
         * Changes [out] for those rows.
         */
        private fun pauses(out: MutableList<LineChords>, ms: List<Long>, hasWords: List<Boolean>): Set<Int> {
            val hidden = HashSet<Int>()
            var i = 0
            while (i < ms.size) {
                if (hasWords[i]) { i++; continue }
                var end = i
                while (end < ms.size && !hasWords[end]) end++
                // The part of this gap: before the next line with words, or after the last line when the pause ends the song.
                val owner = if (end < ms.size) end else ms.lastIndex
                val atEnd = end >= ms.size
                val part = if (atEnd) out[owner].after else out[owner].before
                fun played(e: Extra) = e.kind == ChordKind.Chords || e.kind == ChordKind.Tab
                if (part.any(::played) && part.none { it.kind == ChordKind.Words }) {
                    for (p in i until end) hidden += p
                    // The part's rows only have times guessed between the sung lines around them; the pause tells when the
                    // part really starts. So the first lights up at the pause and the rest follow evenly until the next
                    // line (8 s on at the end, as the timing does). Rows that shared a time keep sharing it (tab plays with
                    // the chords of its part).
                    val groups = mutableListOf<MutableList<Int>>()
                    for (k in part.indices.filter { played(part[it]) }) {
                        val last = groups.lastOrNull()?.last()
                        if (last != null && part[k].ms != null && part[k].ms == part[last].ms) groups.last() += k else groups += mutableListOf(k)
                    }
                    val start = ms[i]
                    val stop = if (!atEnd) ms[owner] else maxOf(start + 8_000, part.mapNotNull { it.ms }.maxOrNull() ?: 0)
                    val lit = part.toMutableList()
                    groups.forEachIndexed { g, ks -> ks.forEach { lit[it] = lit[it].copy(from = start + (stop - start) * g / groups.size) } }
                    out[owner] = if (atEnd) out[owner].copy(after = lit) else out[owner].copy(before = lit)
                }
                i = end
            }
            return hidden
        }

        /** Lines of tab one after another become one block (its lines joined by newlines), so it can be laid out as one staff. */
        private fun mergeTabs(list: List<Extra>): List<Extra> {
            val out = mutableListOf<Extra>()
            for (e in list) {
                val last = out.lastOrNull()
                if (e.kind == ChordKind.Tab && last != null && last.kind == ChordKind.Tab) {
                    out[out.lastIndex] = last.copy(line = ChordLine(ChordKind.Tab, listOf(ChordPart(text = last.text + "\n" + e.text))))
                } else out += e
            }
            return out
        }

        /** Whether [line] is the rest of the lyric line the sheet lines [so] far went with: together they fit it better. */
        private fun continues(so: List<ChordLine>, line: ChordLine, lyric: String): Boolean {
            if (so.isEmpty()) return false
            val target = foldWords(lyric)
            val now = foldWords(so.joinToString(" ") { it.text })
            val with = now + foldWords(line.text)
            return ChordTimeline.likeness(with, target) > ChordTimeline.likeness(now, target) + 0.05
        }

        /** A word of the sheet: as compared, how long it is, and its chords at letters of it ([Int] the letter, its length = after it). */
        private class SheetWord(val fold: String, val length: Int, val chords: List<Pair<Int, String>>)

        /** A word of a lyric line: where it starts and ends in its line's text, and as compared. */
        private class LyricWord(val line: Int, val start: Int, val end: Int, val fold: String)

        private fun fold(word: String) = foldWords(word).joinToString("")

        private fun sheetWords(lines: List<ChordLine>): List<SheetWord> {
            val out = mutableListOf<SheetWord>()
            for (line in lines) {
                var word = StringBuilder()
                var chords = mutableListOf<Pair<Int, String>>()
                val waiting = mutableListOf<String>()
                fun end() {
                    if (word.isEmpty()) return
                    out += SheetWord(fold(word.toString()), word.length, chords)
                    word = StringBuilder()
                    chords = mutableListOf()
                }
                for (part in line.parts) {
                    part.chord?.let { waiting += it }
                    for (c in part.text) {
                        if (c.isWhitespace()) { end(); continue }
                        if (waiting.isNotEmpty()) { waiting.forEach { chords += word.length to it }; waiting.clear() }
                        word.append(c)
                    }
                }
                // Chords after the last word belong after it.
                if (waiting.isNotEmpty()) {
                    if (word.isNotEmpty()) waiting.forEach { chords += word.length to it }
                    else if (out.isNotEmpty()) { val w = out.removeAt(out.lastIndex); out += SheetWord(w.fold, w.length, w.chords + waiting.map { w.length to it }) }
                }
                end()
            }
            return out
        }

        private fun lyricWords(texts: List<String>): List<LyricWord> = texts.flatMapIndexed { n, text ->
            Regex("\\S+").findAll(text).map { LyricWord(n, it.range.first, it.range.last + 1, fold(it.value)) }.toList()
        }

        private fun same(a: String, b: String) = a.isNotEmpty() && (a == b || ChordTimeline.near(a, b))

        /**
         * The sheet's chords moved onto lyric lines [texts]: each sheet word matched to a lyric word in order (the longest
         * run of equal words), a chord to the same letter of its word; a word without a match goes with its nearest matched
         * neighbour's place. One list of chords per text.
         */
        private fun place(sheet: List<ChordLine>, texts: List<String>): List<List<Placed>> {
            val a = sheetWords(sheet)
            val b = lyricWords(texts)
            val result = texts.map { mutableListOf<Placed>() }
            if (a.isEmpty() || b.isEmpty()) return result
            val n = a.size
            val m = b.size
            val best = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
                best[i][j] = if (same(a[i].fold, b[j].fold)) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
            }
            val match = IntArray(n) { -1 }
            var i = 0
            var j = 0
            while (i < n && j < m) {
                when {
                    same(a[i].fold, b[j].fold) && best[i][j] == best[i + 1][j + 1] + 1 -> { match[i] = j; i++; j++ }
                    best[i + 1][j] >= best[i][j + 1] -> i++
                    else -> j++
                }
            }
            val matched = match.indices.filter { match[it] >= 0 }
            for (s in 0 until n) {
                val word = a[s]
                if (word.chords.isEmpty()) continue
                val exact = match[s] >= 0
                val target = when {
                    exact -> match[s]
                    matched.isEmpty() -> if (n == 1) 0 else Math.round(s.toDouble() * (m - 1) / (n - 1)).toInt()
                    else -> {
                        val near = matched.minWith(compareBy<Int>({ kotlin.math.abs(it - s) }, { if (it < s) 0 else 1 }))
                        (match[near] + (s - near)).coerceIn(0, m - 1)
                    }
                }
                val lw = b[target]
                val length = lw.end - lw.start
                for ((letter, chord) in word.chords) {
                    val at = when {
                        letter >= word.length -> lw.end
                        exact -> lw.start + letter.coerceAtMost(length - 1)
                        else -> lw.start
                    }
                    result[lw.line] += Placed(at, chord, exact)
                }
            }
            return result.map { list -> list.sortedBy { it.at } }
        }
    }
}
