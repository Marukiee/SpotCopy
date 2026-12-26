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
            // Whether a lyric line has a line of the sheet of its own (not only its own words the timeline gave it).
            val own = BooleanArray(lyric.size)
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
            // Lyric lines that get the chords of a sung part the sheet writes in other sounds, spread in order over them.
            val spread = HashMap<Int, List<Placed>>()
            for (row in timeline.rows) {
                val line = row.line
                when {
                    line.kind == ChordKind.Blank -> {}
                    line.kind == ChordKind.Words && row.ms != null && !row.estimated && !row.joins -> {
                        val j = lineAt(row.ms)
                        if (j == null) { pending += Extra(line, row.ms); continue }
                        // Sheet lines just before it that are the start of this lyric line (the sheet put its first words on
                        // a line of their own) go with it, not as rows of their own.
                        val lead = mutableListOf<ChordLine>()
                        while (pending.isNotEmpty() && pending.last().kind == ChordKind.Words && leads(pending.last().line, lead + line, lyric[j].text)) {
                            lead.add(0, pending.removeAt(pending.lastIndex).line)
                        }
                        before[j] += pending
                        pending.clear()
                        sheetFor[j] += lead + line
                        if (!row.lyricsOnly) own[j] = true
                        taken[j] = true
                        last = j
                    }
                    // A sheet line without a time of its own: the rest of the line before it (the sheet broke one lyric line in
                    // two), also across a part name (a part the sheet starts with words the lyrics still sing at the end of the
                    // line before: the part name then stands before the next lyric line), or a line only the sheet has, shown
                    // as an extra row.
                    line.kind == ChordKind.Words && last >= 0 && pending.all { it.kind == ChordKind.Section } &&
                        (row.joins || continues(sheetFor[last], line, reach(last))) -> { sheetFor[last] += line; own[last] = true }
                    else -> pending += Extra(line, row.ms)
                }
            }
            // A stretch of lyric lines without chords with sheet lines with words beside it as extra rows (before, between or
            // right after those lines): when they are the same singing, the sheet lines go with those lyric lines instead
            // (Train, Hey, Soul Sister: the sung intro written in other sounds; Mark, 2026-12-26).
            fun bare(i: Int) = hasWords[i] && i !in spread && sheetFor[i].none { it.chords.isNotEmpty() }
            var i = 0
            while (i < lyric.size) {
                if (!bare(i)) { i++; continue }
                var end = i
                while (end < lyric.size && (bare(end) || !hasWords[end])) end++
                var lines = (i until end).filter { hasWords[it] }
                // The first may share the sheet line before it (one sheet line for two lyric lines).
                val previous = (i - 1 downTo 0).firstOrNull { hasWords[it] }
                if (previous != null && sheetFor[i].isEmpty()) {
                    val so = foldWords(sheetFor[previous].joinToString(" ") { it.text })
                    if (common(so, foldWords(lyric[previous].text + " " + lyric[i].text)) > common(so, foldWords(lyric[previous].text))) lines = lines.drop(1)
                }
                val holders: List<MutableList<Extra>> = (i..end).map { if (it < lyric.size) before[it] else pending }
                val rows = holders.flatMap { h -> h.filter { it.kind == ChordKind.Words } }
                if (lines.isNotEmpty() && rows.any { it.line.chords.isNotEmpty() }) {
                    // The lyric lines right beside the rows: sung sounds go to the sounds next to them, other words to the
                    // one to three lines next to them that are the same singing.
                    val at = i + holders.indexOfFirst { h -> h.any { it.kind == ChordKind.Words } }
                    val earlier = lines.filter { it < at }
                    val later = lines.filter { it >= at }
                    val sheet = rows.map { it.line }
                    fun sounds(side: List<Int>) = side.takeWhile { vocal(lyric[it].text) }
                    val sung = if (!vocal(sheet.joinToString(" ") { it.text })) emptyList()
                        else sounds(later).ifEmpty { sounds(earlier.reversed()).reversed() }
                    val target = sung.ifEmpty {
                        (1..3).asSequence().flatMap { n -> sequenceOf(earlier.takeLast(n), later.take(n)) }
                            .firstOrNull { it.isNotEmpty() && sameSinging(sheet, it.map { k -> lyric[k].text }) }.orEmpty()
                    }
                    if (target.isNotEmpty()) {
                        holders.forEach { h -> h.removeAll { e -> rows.any { it === e } } }
                        if (sung.isNotEmpty()) {
                            spreadOver(sheet, target.map { lyric[it].text }).forEachIndexed { n, chords -> spread[target[n]] = chords }
                        } else {
                            target.forEach { sheetFor[it].clear() }
                            sheetFor[target.first()] += sheet
                            own[target.first()] = true
                        }
                    }
                }
                i = end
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
            // The chords onto the words, for each stretch of lyric lines without a pause or a row between them at once: a sheet
            // line that starts in the lyric line before it, or runs on into the next, still puts each chord on its own word
            // (Flemming, Paracetamollen: a chord on a word at the end of the line before went to the start of the line;
            // Mark, 2026-12-26). A lyric line without a sheet line of its own shares the one before it, also after a pause.
            val run = mutableListOf<Int>()
            fun flush() {
                if (run.any { i -> sheetFor[i].any { it.chords.isNotEmpty() } }) {
                    val placed = place(
                        run.map { sheetFor[it] }, run.map { lyric[it].text }, run.map { own[it] },
                        run.mapIndexed { n, i -> n == 0 || (run[n - 1] + 1 until i).any { !hasWords[it] } },
                    )
                    run.forEachIndexed { n, i -> out[i] = out[i].copy(chords = placed[n]) }
                }
                run.clear()
            }
            for (i in lyric.indices) {
                if (!hasWords[i]) continue
                val sung = spread[i]
                if (sung != null) { flush(); out[i] = out[i].copy(chords = sung); continue }
                val previous = run.lastOrNull()
                if (previous != null && sheetFor[i].isNotEmpty() && (before[i].isNotEmpty() || (previous + 1 until i).any { !hasWords[it] })) flush()
                run += i
            }
            flush()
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

        /**
         * Whether [line] is the rest of the lyric line the sheet lines [so] far went with: together they fit it better, or at
         * least half its words are words of the lyric line the lines so far left over (a last word on a line of its own,
         * which hardly changes the likeness of a long line).
         */
        private fun continues(so: List<ChordLine>, line: ChordLine, lyric: String): Boolean {
            if (so.isEmpty()) return false
            val target = foldWords(lyric)
            val now = foldWords(so.joinToString(" ") { it.text })
            val added = foldWords(line.text)
            val with = now + added
            if (ChordTimeline.likeness(with, target) > ChordTimeline.likeness(now, target) + 0.05) return true
            return added.isNotEmpty() && 2 * (common(with, target) - common(now, target)) >= added.size
        }

        /** Whether [line] is the start of the lyric line the sheet lines [rest] go with: at least half its words are words of that lyric line before the ones they have. */
        private fun leads(line: ChordLine, rest: List<ChordLine>, lyric: String): Boolean {
            val target = foldWords(lyric)
            val now = foldWords(rest.joinToString(" ") { it.text })
            val added = foldWords(line.text)
            return added.isNotEmpty() && 2 * (common(added + now, target) - common(now, target)) >= added.size
        }

        /** Words sung as sounds, not text: hey, oh, ooh, oeh, na, la, yeah, whoa, mm, da, doo. */
        private val sound = Regex("^(?:h?e+y+|h?a+y+|h?a+h*|o+h*|o+e+h*|u+h*|h+u+h*|w+h*o+a*h*|h+o+|n+a+h*|l+a+|d+a+|d+[oiu]+|b+a+|y+e+a*h*|y+a+h*|m+h*|h+m+|w+o+)+$")

        /** Whether [text] is sung sounds: at least three quarters of its words. */
        internal fun vocal(text: String): Boolean {
            val words = foldWords(text)
            return words.isNotEmpty() && words.count { sound.matches(it) } * 4 >= words.size * 3
        }

        /**
         * Whether sheet lines [rows] and lyric lines [lines] are the same singing written apart: both sung sounds, at least
         * half the sheet's words in the lyrics in the same order, or the letters mostly alike ("all right" and "alright").
         */
        private fun sameSinging(rows: List<ChordLine>, lines: List<String>): Boolean {
            val row = rows.joinToString(" ") { it.text }
            val sung = lines.joinToString(" ")
            if (vocal(row) && vocal(sung)) return true
            val a = foldWords(row)
            val b = foldWords(sung)
            if (a.isNotEmpty() && 2 * common(a, b) >= a.size) return true
            val x = a.joinToString("")
            val y = b.joinToString("")
            if (x.isEmpty() || y.isEmpty()) return false
            val best = Array(x.length + 1) { IntArray(y.length + 1) }
            for (i in x.length - 1 downTo 0) for (j in y.length - 1 downTo 0) {
                best[i][j] = if (x[i] == y[j]) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
            }
            return 2.0 * best[0][0] / (x.length + y.length) >= 0.6
        }

        /**
         * The chords of sung sounds the sheet spells otherwise ([sheet]) spread in order over lyric lines [texts]: each at the
         * word at the same place through the letters, never two on one word while there are words left.
         */
        private fun spreadOver(sheet: List<ChordLine>, texts: List<String>): List<List<Placed>> {
            val b = lyricWords(texts)
            val result = texts.map { mutableListOf<Placed>() }
            if (b.isEmpty()) return result
            val total = sheet.sumOf { line -> line.text.count { !it.isWhitespace() } }.coerceAtLeast(1)
            val starts = b.runningFold(0) { sum, w -> sum + (w.end - w.start) }
            var seen = 0
            var previous = -1
            for (line in sheet) for (part in line.parts) {
                val chord = part.chord
                if (chord != null) {
                    if (seen >= total) {
                        result[b.last().line] += Placed(b.last().end, chord, exact = false)
                    } else {
                        val at = seen.toDouble() / total * starts.last()
                        var t = b.indices.last { starts[it] <= at }
                        if (t <= previous) t = minOf(previous + 1, b.size - 1)
                        previous = t
                        result[b[t].line] += Placed(b[t].start, chord, exact = false)
                    }
                }
                seen += part.text.count { !it.isWhitespace() }
            }
            return result.map { list -> list.sortedBy { it.at } }
        }

        /** How many words two lines have in common in the same order. */
        private fun common(a: List<String>, b: List<String>): Int {
            if (a.isEmpty() || b.isEmpty()) return 0
            val best = Array(a.size + 1) { IntArray(b.size + 1) }
            for (i in a.size - 1 downTo 0) for (j in b.size - 1 downTo 0) {
                best[i][j] = if (same(a[i], b[j])) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
            }
            return best[0][0]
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
         * The chords of [groups] (the sheet lines of each lyric line in [texts], empty for a line that has none of its own)
         * moved onto those lines: all the sheet's words matched in order to all the lyric words, a word best to one of its
         * own lyric line, else to one of the line before or after it that that line's own sheet lines leave over (the sheet
         * and the lyrics break the lines in other places). A chord goes to the same letter of its word; a word without a
         * match goes with its nearest matched neighbour's place. One list of chords per text. [own]: whether a text has a line
         * of the sheet of its own (not only its own words); [pause]: whether a pause comes before it.
         */
        private fun place(groups: List<List<ChordLine>>, texts: List<String>, own: List<Boolean> = texts.map { true }, pause: List<Boolean> = texts.map { true }): List<List<Placed>> {
            val a = mutableListOf<SheetWord>()
            val home = mutableListOf<Int>()
            groups.forEachIndexed { g, group -> val words = sheetWords(group); a += words; repeat(words.size) { home += g } }
            val b = lyricWords(texts)
            val result = texts.map { mutableListOf<Placed>() }
            if (a.isEmpty() || b.isEmpty()) return result
            // A lyric line with no sheet line of its own counts as the one before it's (it shares that sheet line).
            val owner = IntArray(texts.size) { it }
            for (t in 1 until texts.size) if (groups.getOrNull(t)?.isEmpty() == true) owner[t] = owner[t - 1]
            fun weight(i: Int, j: Int): Double {
                if (!same(a[i].fold, b[j].fold)) return 0.0
                val line = b[j].line
                if (owner[line] == home[i]) return 1.0
                return if (kotlin.math.abs(line - home[i]) <= 1 || kotlin.math.abs(owner[line] - home[i]) <= 1) 0.5 else 0.0
            }
            val n = a.size
            val m = b.size
            val best = Array(n + 1) { DoubleArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
                val w = weight(i, j)
                best[i][j] = maxOf(best[i + 1][j], best[i][j + 1], if (w > 0) best[i + 1][j + 1] + w else 0.0)
            }
            val match = IntArray(n) { -1 }
            var i = 0
            var j = 0
            while (i < n && j < m) {
                val w = weight(i, j)
                when {
                    w > 0 && best[i][j] == best[i + 1][j + 1] + w -> { match[i] = j; i++; j++ }
                    best[i + 1][j] > best[i][j + 1] || (best[i + 1][j] == best[i][j + 1] && b[j].line >= home[i]) -> i++
                    // On a tie, a word of a lyric line before the sheet word's own is passed, not the sheet word: it waits
                    // for its own line (a repeated word keeps its first chord there).
                    else -> j++
                }
            }
            // Two or more chords a sheet line plays after its last word: the lyric line they went to, where, and their places
            // in its list.
            val loose = mutableListOf<Triple<Int, Int, List<Int>>>()
            for (s in 0 until n) {
                val word = a[s]
                if (word.chords.isEmpty()) continue
                val exact = match[s] >= 0
                val target = if (exact) match[s] else {
                    // Within the lyric lines of its own sheet line: its own, those that share it, and those its words went to.
                    val group = a.indices.filter { home[it] == home[s] }
                    val matched = group.filter { match[it] >= 0 }
                    val lines = (texts.indices.filter { owner[it] == home[s] } + matched.map { b[match[it]].line }).toSet()
                    val span = b.indices.filter { b[it].line in lines }
                    val low = span.firstOrNull() ?: 0
                    val high = span.lastOrNull() ?: (m - 1)
                    if (matched.isEmpty()) {
                        val k = s - (group.firstOrNull() ?: s)
                        low + if (group.size <= 1) 0 else Math.round(k.toDouble() * (high - low) / (group.size - 1)).toInt()
                    } else {
                        // The nearest matched word, the one before on a tie.
                        val near = matched.minWith(compareBy<Int>({ kotlin.math.abs(it - s) }, { if (it < s) 0 else 1 }))
                        (match[near] + (s - near)).coerceIn(low, high)
                    }
                }
                val lw = b[target]
                val length = lw.end - lw.start
                val after = mutableListOf<Int>()
                for ((letter, chord) in word.chords) {
                    val at = when {
                        letter >= word.length -> lw.end
                        exact -> lw.start + letter.coerceAtMost(length - 1)
                        else -> lw.start
                    }
                    if (letter >= word.length) after += result[lw.line].size
                    result[lw.line] += Placed(at, chord, exact)
                }
                if (after.size >= 2) loose += Triple(lw.line, lw.end, after)
            }
            // Those chords play over what is sung after that word: the rest of its line and the sung lines right after it that
            // the sheet doesn't have (the oh's after a chorus, an echo, an ad-lib). With such lines after it they go there, in
            // order, evenly over the words, onto no more of those lines than there are chords, and several on one word over its
            // sounds (oh-oh-oh-oh); without them they stay, and so they do when the sheet goes on on that line (Smallpools,
            // Lovetap!; Mark, 2026-12-26).
            // The lyric words a word of the sheet itself went to (not the words the timeline gave a line it doesn't have).
            val sheetWord = BooleanArray(m)
            for (s in 0 until n) if (match[s] >= 0 && own[home[s]]) sheetWord[match[s]] = true
            val drop = texts.map { mutableSetOf<Int>() }
            val added = texts.map { mutableListOf<Placed>() }
            for ((line, at, places) in loose) {
                if (b.indices.any { sheetWord[it] && b[it].line == line && b[it].start >= at }) continue
                if (result[line].indices.any { it !in places && result[line][it].at > at }) continue
                val lines = (line + 1 until texts.size)
                    .takeWhile { t -> !pause[t] && !own[t] && result[t].isEmpty() && added[t].isEmpty() && b.indices.none { sheetWord[it] && b[it].line == t } }
                    .take(places.size)
                if (lines.isEmpty()) continue
                val words = b.filter { (it.line == line && it.start >= at) || it.line in lines }
                drop[line] += places
                places.indices.groupBy { k -> k * words.size / places.size }.forEach { (w, ks) ->
                    val word = words[w]
                    val text = texts[word.line].substring(word.start, word.end)
                    val sounds = listOf(0) + (1 until text.length).filter { text[it - 1] == '-' && text[it].isLetter() }
                    ks.forEachIndexed { j, k -> added[word.line] += Placed(word.start + sounds[j * sounds.size / ks.size], result[line][places[k]].chord, exact = false) }
                }
            }
            return result.mapIndexed { l, list -> (list.filterIndexed { k, _ -> k !in drop[l] } + added[l]).sortedBy { it.at } }
        }
    }
}
