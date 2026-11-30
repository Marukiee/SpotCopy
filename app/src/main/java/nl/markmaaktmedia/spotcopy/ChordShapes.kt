package nl.markmaaktmedia.spotcopy

/**
 * How to play a chord on a guitar in standard tuning: for every string (low E first) the fret, 0 for open and null for
 * not played. Worked out for any chord name, the same way as the Mac (ChordShapes.swift).
 */
data class Voicing(val frets: List<Int?>) {
    val text: String get() = frets.joinToString(if (frets.any { (it ?: 0) > 9 }) "-" else "") { it?.toString() ?: "x" }

    /** The lowest fret pressed, 0 when only open strings sound. */
    val lowest: Int get() = frets.filterNotNull().filter { it > 0 }.minOrNull() ?: 0
    val highest: Int get() = frets.filterNotNull().maxOrNull() ?: 0

    /** The fret the diagram starts at: 1 when the chord fits the first frets, else the lowest fret pressed. */
    val startFret: Int get() = if (highest <= 4) 1 else lowest

    /** A finger lying across strings at the lowest fret: from which string to which (low E is 0), when it does. */
    val barre: Triple<Int, Int, Int>?
        get() {
            val low = lowest
            if (low == 0) return null
            val at = frets.indices.filter { frets[it] == low }
            val first = at.firstOrNull() ?: return null
            val last = at.last()
            if (last <= first || !(first..last).all { (frets[it] ?: -1) >= low }) return null
            val fingers = frets.filterNotNull().count { it > 0 }
            if (fingers <= 4 && at.size < 3) return null
            return Triple(first, last, low)
        }

    companion object {
        /** From "x32010" or, with frets above 9, "x-10-12-12-11-x". */
        fun of(text: String): Voicing? {
            val parts = if (text.contains('-')) text.split('-') else text.map { it.toString() }
            return if (parts.size == 6) Voicing(parts.map { it.toIntOrNull() }) else null
        }
    }
}

object ChordShapes {
    /** Standard tuning, low to high, as notes in the octave (E is 4). */
    val tuning = listOf(4, 9, 2, 7, 11, 4)

    /** The shapes most players reach for first, for the chords every song has. The rest is worked out. */
    private val common = mapOf(
        "C" to "x32010", "C7" to "x32310", "Cmaj7" to "x32000", "Cadd9" to "x32033", "Cm" to "x35543",
        "D" to "xx0232", "D7" to "xx0212", "Dm" to "xx0231", "Dm7" to "xx0211", "Dmaj7" to "xx0222", "Dsus2" to "xx0230", "Dsus4" to "xx0233",
        "E" to "022100", "E7" to "020100", "Em" to "022000", "Em7" to "022030", "Emaj7" to "021100", "Esus4" to "022200",
        "F" to "133211", "Fmaj7" to "xx3210", "Fm" to "133111",
        "G" to "320003", "G7" to "320001", "Gmaj7" to "320002", "Gsus4" to "330013",
        "A" to "x02220", "A7" to "x02020", "Am" to "x02210", "Am7" to "x02010", "Amaj7" to "x02120", "Asus2" to "x02200", "Asus4" to "x02230",
        "B" to "x24442", "B7" to "x21202", "Bm" to "x24432", "Bm7" to "x20202",
        "F#" to "244322", "F#m" to "244222", "F#7" to "242322", "C#" to "x46664", "C#m" to "x46654", "G#m" to "466444",
        "Ab" to "466544", "Bb" to "x13331", "Bbm" to "x13321", "Eb" to "x68886", "Ebm" to "x68876", "Gm" to "355333",
        "D/F#" to "200232", "G/B" to "x20003", "C/G" to "332010", "C/E" to "032010", "Am/G" to "302210", "F/C" to "x33211",
    )

    data class Notes(val root: Int, val tones: List<Int>, val required: Set<Int>, val bass: Int)

    /** The notes of a chord name as places in the octave, and the bass of a slash chord. Null for what is not a chord. */
    fun notes(chord: String): Notes? {
        if (!Chord.isChord(chord)) return null
        val root = Chord.note(chord) ?: return null
        var name = chord.drop(root.second)
        var bass = root.first
        val slash = name.lastIndexOf('/')
        if (slash >= 0) Chord.note(name.substring(slash + 1))?.let { bass = it.first; name = name.substring(0, slash) }
        var rest = name.replace("(", "").replace(")", "")
        var third: Int? = 4
        var fifth = 7
        val extra = mutableListOf<Int>()
        fun take(prefix: String): Boolean { if (!rest.startsWith(prefix)) return false; rest = rest.drop(prefix.length); return true }
        fun number(): Int? { val digits = rest.takeWhile { it.isDigit() }; rest = rest.drop(digits.length); return digits.toIntOrNull() }
        if (take("maj") || take("M")) {
            val n = number() ?: 7
            extra += 11
            if (n >= 9) extra += 2
            if (n >= 13) extra += 9
        } else if (take("min") || (rest.startsWith("m") && !rest.startsWith("maj") && take("m"))) {
            third = 3
            if (take("maj") || take("M")) { extra += 11; number() }
        } else if (take("dim") || take("°")) {
            third = 3; fifth = 6
            if (take("7")) extra += 9
        } else if (take("ø")) {
            third = 3; fifth = 6; extra += 10; number()
        } else if (take("aug") || take("+")) {
            fifth = 8
        }
        when (number()) {
            5 -> third = null
            6 -> extra += 9
            7 -> extra += 10
            9 -> extra += listOf(10, 2)
            11 -> extra += listOf(10, 5)
            13 -> extra += listOf(10, 9)
            69 -> extra += listOf(9, 2)
        }
        while (rest.isNotEmpty()) {
            when {
                take("sus") -> { val n = number() ?: 4; third = if (n == 2) 2 else 5 }
                take("add") -> { val n = number() ?: 9; extra += mapOf(2 to 2, 9 to 2, 4 to 5, 11 to 5, 6 to 9, 13 to 9)[n] ?: 2 }
                take("b") || take("-") -> { val n = number() ?: 0; if (n == 5) fifth = 6 else mapOf(9 to 1, 13 to 8)[n]?.let { extra += it } }
                take("#") || take("+") -> { val n = number() ?: 0; if (n == 5) fifth = 8 else mapOf(9 to 3, 11 to 6)[n]?.let { extra += it } }
                else -> rest = rest.drop(1)
            }
        }
        val intervals = listOf(0) + listOfNotNull(third) + listOf(fifth) + extra
        val tones = intervals.map { (root.first + it) % 12 }
        val required = tones.toMutableSet()
        if (extra.size >= 2 || (extra.size == 1 && third != null)) required.remove((root.first + fifth) % 12)
        if (extra.size >= 3) required.remove(root.first)
        return Notes(root.first, tones.toSet().sorted(), required, bass)
    }

    private val known = HashMap<String, List<Voicing>>()

    /** Ways to play a chord, the usual one first, then up the neck. Empty for what is not a chord. */
    @Synchronized
    fun voicings(chord: String): List<Voicing> = known.getOrPut(chord) { work(chord) }

    private fun work(chord: String): List<Voicing> {
        val notes = notes(chord) ?: return emptyList()
        val tones = notes.tones.toSet() + notes.bass
        val scored = mutableListOf<Pair<Voicing, Double>>()
        val seen = HashSet<List<Int?>>()
        for (start in 0..11) {
            val options = tuning.map { open ->
                val list = mutableListOf<Int?>(null)
                if (start <= 3 && (open % 12) in tones) list += 0
                val from = maxOf(1, start)
                for (fret in from..from + 3) if ((open + fret) % 12 in tones) list += fret
                list
            }
            fun walk(string: Int, frets: List<Int?>) {
                if (string == 6) {
                    if (frets in seen) return
                    val s = score(frets, notes) ?: return
                    seen += frets
                    scored += Voicing(frets) to s
                    return
                }
                for (o in options[string]) walk(string + 1, frets + o)
            }
            walk(0, emptyList())
        }
        val firsts = listOfNotNull(common[chord]?.let { Voicing.of(it) })
        val list = firsts + scored.sortedBy { it.second }.map { it.first }.filter { it !in firsts }
        val picked = mutableListOf<Voicing>()
        val perRegion = HashMap<Int, Int>()
        for (v in list) {
            val region = v.lowest / 2
            if ((perRegion[region] ?: 0) >= 2 && v !in firsts) continue
            perRegion[region] = (perRegion[region] ?: 0) + 1
            picked += v
            if (picked.size == 8) break
        }
        val head = picked.take(maxOf(1, firsts.size))
        return head + picked.drop(head.size).sortedBy { it.lowest }
    }

    /** Lower is easier and more usual; null when the shape can't be played or misses the chord. */
    private fun score(frets: List<Int?>, notes: Notes): Double? {
        val played = frets.indices.filter { frets[it] != null }
        if (played.size < 4) return null
        val low = played.first()
        val inside = (low..5).count { frets[it] == null }
        if (inside > 1) return null
        val sounds = played.map { (tuning[it] + frets[it]!!) % 12 }
        if (sounds.first() != notes.bass || !sounds.toSet().containsAll(notes.required)) return null
        val pressed = played.mapNotNull { frets[it] }.filter { it > 0 }
        val lowest = pressed.minOrNull() ?: 0
        if ((pressed.maxOrNull() ?: 0) - lowest > 3) return null
        val voicing = Voicing(frets)
        val barre = voicing.barre
        var fingers = pressed.size
        if (barre != null) fingers = pressed.size - (frets.subList(barre.first, barre.second + 1).count { it == barre.third } - 1)
        if (fingers > 4) return null
        if (barre != null && frets.subList(barre.first, barre.second + 1).contains(0)) return null
        var score = lowest * 1.2 + fingers * 0.8 + (6 - played.size) * 0.9 + inside * 3.5
        score += ((pressed.maxOrNull() ?: 0) - lowest) * 0.6
        val open = played.count { frets[it] == 0 }
        score += if (lowest <= 3) -open * 0.5 else open * 1.5
        if (barre != null) score += 1.5
        return score
    }
}
