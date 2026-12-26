package nl.markmaaktmedia.spotcopy

/**
 * A chord sheet laid along the song: its lines in the order they are sung, each with the moment it starts, borrowed from
 * the synced lyrics by comparing the words. Nobody times anything by hand. The same rules as the Mac (ChordTiming.swift).
 *
 * With synced lyrics the lyrics page shows the lyrics' own lines with the chords moved onto them (ChordLyrics, Android
 * since 2026-11-30), so switching chords changes no word; the sheet's own lines are shown only without synced lyrics. A part
 * the sheet writes once and the song sings three times (a chorus) is shown each time. Lines without words (intro, solo)
 * get a time between their neighbours. Without synced lyrics the sheet is shown as it is, untimed.
 */
data class ChordTimeline(val rows: List<Row>, val synced: Boolean, val matched: Int = 0, val sung: Int = 0) {
    /**
     * [ms]: when the line starts; null for part names, blank lines and every line of an untimed sheet. [joins]: the second
     * of two sheet lines for one sung line, the rest of the line before it, not a line of its own. [lyricsOnly]: a sung line
     * the sheet doesn't have, its own words without chords.
     */
    data class Row(val line: ChordLine, val ms: Long? = null, val estimated: Boolean = false, val joins: Boolean = false, val lyricsOnly: Boolean = false)

    /** The row played at a moment: the last timed row that has started. -1 before the first and for an untimed sheet. */
    fun index(atMs: Long): Int {
        var found = -1
        for ((i, row) in rows.withIndex()) {
            val t = row.ms ?: continue
            if (t <= atMs) found = i else break
        }
        return found
    }

    companion object {
        /** Two lines are taken as the same from this likeness on (0 nothing alike, 1 the same words). */
        private const val THRESHOLD = 0.55

        fun untimed(sheet: ChordSheet) = ChordTimeline(sheet.lines.map { Row(it) }, synced = false)

        fun make(sheet: ChordSheet, lyrics: Words?, durationMs: Long? = null): ChordTimeline {
            val sung = if (lyrics?.synced == true) lyrics.lines.filter { foldWords(it.text).isNotEmpty() } else emptyList()
            if (sung.isEmpty()) return untimed(sheet)
            val sheetIndex = sheet.lines.indices.filter { sheet.lines[it].kind == ChordKind.Words && foldWords(sheet.lines[it].text).isNotEmpty() }
            val a = sheetIndex.map { foldWords(sheet.lines[it].text) }
            val b = sung.map { foldWords(it.text) }
            val lineFor = HashMap<Int, Int>()
            val sharesPrevious = HashSet<Int>()
            // The second of two sheet lines for one sung line, by the first (a last word put on a line of its own).
            val restOf = HashMap<Int, Int>()
            for (p in align(a, b)) {
                lineFor[p.b] = sheetIndex[p.a]
                if (p.bCount == 2) sharesPrevious += p.b + 1
                if (p.aCount == 2) restOf[sheetIndex[p.a]] = sheetIndex[p.a + 1]
            }
            // A sung line without a place in order may still be in the sheet elsewhere: a chorus written once, or a part the
            // sheet puts in another order. Those sheet lines are shown where they are sung, not also in their own place.
            val elsewhere = HashMap<Int, Int>()
            for (j in b.indices) {
                if (lineFor.containsKey(j) || j in sharesPrevious) continue
                val best = a.indices.maxByOrNull { likeness(b[j], a[it]) } ?: continue
                if (likeness(b[j], a[best]) >= THRESHOLD) elsewhere[j] = sheetIndex[best]
            }
            val shownElsewhere = elsewhere.values.toSet() - lineFor.values.toSet()
            // Too little fits (a sheet of another song or version): the sheet as it is, untimed, rather than mixed with the lyrics.
            val fits = lineFor.size + sharesPrevious.size + elsewhere.size
            if (fits < 2 || fits < sung.size * 0.25) return untimed(sheet).copy(matched = fits, sung = sung.size)

            val rows = mutableListOf<Row>()
            var next = 0
            fun catchUp(end: Int) {
                for (k in next until maxOf(next, end)) if (k !in shownElsewhere) rows += Row(sheet.lines[k])
            }
            for ((j, entry) in sung.withIndex()) {
                if (j in sharesPrevious) continue
                val s = lineFor[j]
                val source = elsewhere[j]
                if (s != null && s >= next) {
                    catchUp(s)
                    rows += Row(sheet.lines[s], entry.ms)
                    next = s + 1
                    // Its rest right after it, marked as such, so it goes with this sung line and is not shown again on its
                    // own (Flemming, Paracetamollen: its last word on a line of its own came twice; Mark, 2026-12-26).
                    restOf[s]?.let { rest ->
                        catchUp(rest)
                        rows += Row(sheet.lines[rest], joins = true)
                        next = rest + 1
                    }
                } else if (source != null) {
                    // Under its part's name when it is the part's first line.
                    val head = (source - 1 downTo 0).firstOrNull { sheet.lines[it].kind != ChordKind.Blank }
                    if (head != null && sheet.lines[head].kind == ChordKind.Section && rows.lastOrNull()?.line != sheet.lines[head]) {
                        if (rows.isNotEmpty() && rows.last().line.kind != ChordKind.Blank) rows += Row(ChordLine.blank)
                        rows += Row(sheet.lines[head])
                    }
                    rows += Row(sheet.lines[source], entry.ms)
                } else {
                    // Only in the lyrics (an ad-lib, a part the sheet leaves out): the words at their time, without chords.
                    rows += Row(ChordLine.words(ChordPart(text = entry.text)), entry.ms, lyricsOnly = true)
                }
            }
            catchUp(sheet.lines.size)
            return ChordTimeline(estimate(rows, durationMs), synced = true, matched = fits, sung = sung.size)
        }

        /** Lines of chords and words that got no time get one between their timed neighbours, spread evenly. */
        private fun estimate(input: List<Row>, endMs: Long?): List<Row> {
            val rows = input.toMutableList()
            val timed = rows.indices.filter { rows[it].ms != null }
            if (timed.isEmpty()) return rows
            fun spread(range: List<Int>, start: Long, stop: Long, includeStart: Boolean) {
                val open = range.filter { rows[it].line.kind == ChordKind.Words || rows[it].line.kind == ChordKind.Chords }
                if (open.isEmpty() || stop <= start) return
                val steps = open.size + if (includeStart) 0 else 1
                open.forEachIndexed { n, i ->
                    rows[i] = rows[i].copy(ms = start + (stop - start) * (n + if (includeStart) 0 else 1) / steps, estimated = true)
                }
            }
            spread((0 until timed.first()).toList(), 0, rows[timed.first()].ms!!, true)
            for ((p, q) in timed.zipWithNext()) if (q > p + 1) spread((p + 1 until q).toList(), rows[p].ms!!, rows[q].ms!!, false)
            val last = timed.last()
            if (last + 1 < rows.size) spread((last + 1 until rows.size).toList(), rows[last].ms!!, maxOf(endMs ?: 0, rows[last].ms!! + 8000), false)
            return rows
        }

        /**
         * How alike two lines are: the words they share, counted both ways, of all their words. A word spelt a little
         * differently (colour and color, mornin and morning) counts as shared.
         */
        fun likeness(a: List<String>, b: List<String>): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val counts = HashMap<String, Int>()
            for (w in a) counts[w] = (counts[w] ?: 0) + 1
            var shared = 0
            val left = mutableListOf<String>()
            for (w in b) { val c = counts[w] ?: 0; if (c > 0) { shared++; counts[w] = c - 1 } else left += w }
            val rest = counts.flatMap { (w, c) -> List(c) { w } }.toMutableList()
            for (w in left) {
                if (w.length < 4) continue
                val k = rest.indexOfFirst { near(it, w) }
                if (k >= 0) { shared++; rest.removeAt(k) }
            }
            return 2.0 * shared / (a.size + b.size)
        }

        /** One letter different, added or left out (two for long words). */
        fun near(a: String, b: String): Boolean {
            val limit = if (minOf(a.length, b.length) >= 8) 2 else 1
            if (kotlin.math.abs(a.length - b.length) > limit || minOf(a.length, b.length) < 4) return false
            var previous = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val current = IntArray(b.length + 1)
                current[0] = i
                for (j in 1..b.length) current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (current.min() > limit) return false
                previous = current
            }
            return previous[b.length] <= limit
        }

        private data class Match(val a: Int, val b: Int, val aCount: Int = 1, val bCount: Int = 1)

        /**
         * The sheet's lines matched to the sung lines in order, the best total likeness, where a line may go unmatched and one
         * line may stand for two on the other side (the sheet and the lyrics often break lines differently).
         */
        private fun align(a: List<List<String>>, b: List<List<String>>): List<Match> {
            val n = a.size
            val m = b.size
            if (n == 0 || m == 0) return emptyList()
            val best = Array(n + 1) { DoubleArray(m + 1) }
            val move = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
                var score = best[i + 1][j]
                var step = 1
                if (best[i][j + 1] > score) { score = best[i][j + 1]; step = 2 }
                val one = likeness(a[i], b[j])
                if (one >= THRESHOLD && one * 2 + best[i + 1][j + 1] > score) { score = one * 2 + best[i + 1][j + 1]; step = 3 }
                // One line for two only when the pair fits better than either line alone: an ad-lib before a line must not
                // be taken into it.
                if (j + 1 < m) {
                    val two = likeness(a[i], b[j] + b[j + 1])
                    if (two >= THRESHOLD && two > one && two > likeness(a[i], b[j + 1]) && two * 3 + best[i + 1][j + 2] > score) { score = two * 3 + best[i + 1][j + 2]; step = 4 }
                }
                if (i + 1 < n) {
                    val two = likeness(a[i] + a[i + 1], b[j])
                    if (two >= THRESHOLD && two > one && two > likeness(a[i + 1], b[j]) && two * 3 + best[i + 2][j + 1] > score) { score = two * 3 + best[i + 2][j + 1]; step = 5 }
                }
                best[i][j] = score
                move[i][j] = step
            }
            val pairs = mutableListOf<Match>()
            var i = 0
            var j = 0
            while (i < n && j < m) {
                when (move[i][j]) {
                    2 -> j++
                    3 -> { pairs += Match(i, j); i++; j++ }
                    4 -> { pairs += Match(i, j, bCount = 2); i++; j += 2 }
                    5 -> { pairs += Match(i, j, aCount = 2); i += 2; j++ }
                    else -> i++
                }
            }
            return pairs
        }
    }
}
