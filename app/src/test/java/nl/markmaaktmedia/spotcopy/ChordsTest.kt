package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chord sheets: ChordPro in and out, chord names moved by half tones, Ultimate Guitar turned into ChordPro. All made up. */
class ChordsTest {
    @Test fun chordNames() {
        for (n in listOf("G", "Em7", "Cadd9", "D/F#", "Bbmaj7", "F#m7b5", "Asus2", "E7(#9)", "Cmaj7/G", "Adim7", "Ab", "C#m")) assertTrue(n, Chord.isChord(n))
        for (w in listOf("Bad", "Do", "Go", "Den", "Ex", "Am I", "the", "x2", "N.C.")) assertFalse(w, Chord.isChord(w))
    }

    @Test fun transposing() {
        assertEquals("A", Chord.transpose("G", 2, null))
        assertEquals("E/G#", Chord.transpose("D/F#", 2, false))
        assertEquals("Dm7", Chord.transpose("Em7", -2, null))
        assertEquals("Db", Chord.transpose("C", 1, true))
        assertEquals("C#", Chord.transpose("C", 1, false))
        assertEquals("N.C.", Chord.transpose("N.C.", 3, null))
        assertEquals(true, Chord.prefersFlats("F"))
        assertEquals(true, Chord.prefersFlats("Dm"))
        assertEquals(false, Chord.prefersFlats("A"))
        assertNull(Chord.prefersFlats("C"))
    }

    private val pro = """
        {title: Blue Hour}
        {artist: Odile Brandt}
        {key: G}
        {capo: 2}

        {comment: Verse 1}
        [G]The streetlights [D]hum a quiet [Em]tune
        The city [C]folds into the blue

        {start_of_chorus}
        [G] [D] [Em] [C]
        {end_of_chorus}
        # a remark that is not shown
        {start_of_tab}
        e|-----0---|
        {end_of_tab}
    """.trimIndent()

    @Test fun theSameChordRightAfterItselfShowsOnce() {
        // Mark, 2026-12-26: "1 keer is goed". Compared as shown, so after Simplify E7 is E too.
        assertEquals(listOf(false, true, true, true, false, true), repeated(listOf("E", "E", "E", "E", "Am", "Am")))
        assertEquals(listOf(false, false, false, false), repeated(listOf("E", "E7", "E", "E7")))
        val words = ChordPro.parse("[C]Paper boats a[C]long the [G]harbour [G]wall").lines.first()
        assertEquals(listOf(false, true, false, true), words.repeated.filterIndexed { i, _ -> words.parts[i].chord != null })
        // In a line of only chords one stays when something stands between them: a bar line, N.C., x2.
        val bars = ChordPro.parse("[G] [G] | [G] [C] [C]").lines.first()
        assertEquals(listOf(false, true, false, false, true), bars.repeated.filterIndexed { i, _ -> bars.parts[i].chord != null })
    }

    @Test fun noChordMarksAreNotTheSongsChords() {
        // [N.C.] and [x2] stay on the sheet, but are not counted, and don't set the home key.
        assertEquals(listOf("C", "Dm"), ChordPro.parse("[C]Een [N.C.]twee [Dm]drie [x2]").chords)
        // Over the words it still stands.
        assertEquals(listOf("C", "N.C.", "Dm", "x2"), ChordPro.parse("[C]Een [N.C.]twee [Dm]drie [x2]").lines.flatMap { it.chords })
    }

    @Test fun chordPro() {
        val sheet = ChordPro.parse(pro)
        assertEquals("Blue Hour", sheet.title)
        assertEquals("Odile Brandt", sheet.artist)
        assertEquals("G", sheet.key)
        assertEquals(2, sheet.capo)
        assertEquals(ChordLine.section("Verse 1"), sheet.lines[0])
        assertEquals(listOf(ChordPart("G", "The streetlights "), ChordPart("D", "hum a quiet "), ChordPart("Em", "tune")), sheet.lines[1].parts)
        assertEquals(ChordPart(text = "The city "), sheet.lines[2].parts.first())
        assertTrue(sheet.lines.contains(ChordLine.section("Chorus")))
        assertTrue(sheet.lines.any { it.kind == ChordKind.Chords && it.chords == listOf("G", "D", "Em", "C") })
        assertEquals("e|-----0---|", sheet.lines.last().text)
        assertFalse(sheet.lines.any { it.text.contains("remark") })
        assertEquals(sheet, ChordPro.parse(ChordPro.format(sheet)))
        assertEquals(listOf("G", "D", "Em", "C"), sheet.shapes(2, 0).chords)
        assertEquals(listOf("A", "E", "F#m", "D"), sheet.shapes(0, 0).chords)
        assertEquals(listOf("Bb", "F", "Gm", "Eb"), sheet.shapes(2, 3).chords)
        assertEquals("Bb", sheet.shapes(2, 3).key)
    }

    @Test fun ultimateGuitarCopied() {
        val copied = """
            Blue Hour Chords by Odile Brandt
            Capo: 2nd fret
            Tuning: E A D G B E

            [Intro]
            G  D  Em  C   x2

            [Verse 1]
            G                D
            The streetlights hum a quiet tune
                   Em            C
            The city folds into the blue

            [Chorus]
            C        G
             Stay a little longer
        """.trimIndent()
        val ug = UltimateGuitar.sheet(copied)
        assertEquals("Blue Hour", ug.title)
        assertEquals("Odile Brandt", ug.artist)
        assertEquals(2, ug.capo)
        assertEquals(ChordLine.section("Intro"), ug.lines[0])
        assertEquals(listOf("G", "D", "Em", "C"), ug.lines[1].chords)
        assertTrue(ug.lines[1].text.contains("x2"))
        assertEquals(listOf(ChordPart("G", "The streetlights "), ChordPart("D", "hum a quiet tune")), ug.lines.first { it.text == "The streetlights hum a quiet tune" }.parts)
        assertEquals(ChordPart(text = "The cit"), ug.lines.first { it.text == "The city folds into the blue" }.parts.first())
        assertEquals("C", ug.lines.first { it.text == "Stay a little longer" }.parts.first().chord)
        assertFalse(ug.lines.any { it.text.lowercase().contains("tuning") })
    }

    @Test fun ultimateGuitarMarkup() {
        val raw = UltimateGuitar.sheet("[Verse 1]\n[tab][ch]Am[/ch]        [ch]F[/ch]\nTwo coffees going cold[/tab]\n[tab]e|---0---0---|\nB|---1---1---|[/tab]")
        assertTrue(raw.lines.any { it.parts == listOf(ChordPart("Am", "Two coffee"), ChordPart("F", "s going cold")) })
        assertEquals(2, raw.lines.count { it.kind == ChordKind.Tab })
        assertTrue(ChordPro.format(raw).contains("[Am]Two coffee[F]s going cold"))
        assertEquals(raw, ChordText.sheet("[Verse 1]\n[tab][ch]Am[/ch]        [ch]F[/ch]\nTwo coffees going cold[/tab]\n[tab]e|---0---0---|\nB|---1---1---|[/tab]"))
        assertEquals(ChordPro.parse(pro), ChordText.sheet(pro))
    }

    @Test fun wordsAndChordsWrapTogether() {
        val words = chordWords(ChordPro.line("And [Am]every[F]thing is [G]slow").parts)
        assertEquals(listOf(ChordPiece(null, "And")), words[0])
        assertEquals(listOf(ChordPiece("Am", "every"), ChordPiece("F", "thing")), words[1])
        assertEquals(listOf(ChordPiece("G", "slow")), words.last())
    }

    @Test fun simplifyAsUltimateGuitar() {
        val cases = mapOf(
            "C" to "C", "Am" to "Am", "Cmaj7" to "C", "CM7" to "C", "Am7" to "Am", "Dsus4" to "D", "Asus2" to "A", "Gadd9" to "G",
            "E5" to "E", "G/B" to "G", "Am/G" to "Am", "F#m7b5" to "F#m", "Bdim" to "Bm", "C°7" to "Cm", "Caug" to "C", "C+" to "C",
            "Bb7" to "Bb", "Ebmaj9" to "Eb", "Cm(maj7)" to "Cm", "Dmin7" to "Dm", "D7sus4" to "D", "C6" to "C", "Am6" to "Am",
            "N.C." to "N.C.", "x2" to "x2",
        )
        cases.forEach { (from, to) -> assertEquals(from, to, Chord.simplify(from)) }
        // The sheet keeps its words; only the chords change.
        val sheet = ChordPro.parse("[Cmaj7]Paper boats [G/B]along the [Am7]wall").simplified()
        assertEquals(listOf("C", "G", "Am"), sheet.lines.first().chords)
        assertEquals("Paper boats along the wall", sheet.lines.first().text)
    }

    @Test fun repeatsKeepALineOfChords() {
        val line = ChordPro.line("[Em] [Bm] [Am] [Am] x2")
        assertEquals(ChordKind.Chords, line.kind)
        assertEquals("\u00D72", line.repeat)
        assertEquals("\u00D73", ChordPro.line("[G] | [D] | (x3)").repeat)
        assertEquals("\u00D72", ChordPro.line("[C] [F] 2x").repeat)
        assertEquals(ChordKind.Chords, ChordPro.line("[G] N.C. [D]").kind)
        // A bare number is no repeat, and real words stay words.
        assertEquals(null, ChordPro.line("[G] [D] 3").repeat)
        assertEquals(ChordKind.Words, ChordPro.line("[G]Paper boats x2").kind)
    }

    @Test fun capoInTheText() {
        val pro = "{title: Made Up}\n{artist: Nobody}\n\n{comment: Verse}\n[G]Paper boats"
        val two = ChordText.settingCapo(2, pro)
        assertEquals(listOf("{title: Made Up}", "{artist: Nobody}", "{capo: 2}", ""), two.lines().take(4))
        assertEquals(2, ChordText.sheet(two).capo)
        assertEquals("{capo: 3}", ChordText.settingCapo(3, two).lines()[2])
        assertEquals(pro, ChordText.settingCapo(0, two))
        // A page from Ultimate Guitar gets "Capo: N" on top.
        val ug = "[Verse]\nG       D\nPaper boats along the wall"
        assertEquals("Capo: 4", ChordText.settingCapo(4, ug).lines().first())
        assertEquals(ug, ChordText.settingCapo(0, ChordText.settingCapo(4, ug)))
    }
}
