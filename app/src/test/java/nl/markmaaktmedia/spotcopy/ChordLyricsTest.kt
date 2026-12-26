package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sheet's chords moved onto the lyrics' own lines, so switching chords on changes no word. All made up. */
class ChordLyricsTest {
    private fun lrc(vararg lines: String) = Words(lines.mapIndexed { i, t -> Line(10_000L + i * 5_000L, t) }, synced = true)
    private fun make(sheet: String, words: Words) = ChordLyrics.make(ChordTimeline.make(ChordPro.parse(sheet), words), words)!!
    /** The chords of a line as "chord@word": which word of the lyric line each one lands on. */
    private fun ChordLyrics.on(i: Int, text: String) = this[i]!!.chords.map { p -> "${p.chord}@${text.substring(p.at).substringBefore(' ').ifEmpty { "end" }}" }

    @Test fun sameWordsSameLetters() {
        val words = lrc("Paper boats along the harbour wall", "Neon fading into blue")
        val c = make("[Am]Paper boats a[F]long the harbour [C]wall\n[G]Neon fading into [Am]blue", words)
        assertEquals(listOf("Am@Paper", "F@long", "C@wall"), c.on(0, words.lines[0].text))
        assertEquals(listOf("G@Neon", "Am@blue"), c.on(1, words.lines[1].text))
        // "a[F]long": on the second letter of "along", as in the sheet.
        assertEquals(words.lines[0].text.indexOf("along") + 1, c[0]!!.chords[1].at)
    }

    @Test fun otherSpellingsAndAWordOnlyTheSheetHas() {
        val words = lrc("Tonight the city sleeps", "Because you never called")
        val c = make("[G]Tonite the city [D]sleeps\n'Cause you [C]never, ever [G]called", words)
        assertEquals(listOf("G@Tonight", "D@sleeps"), c.on(0, words.lines[0].text))
        // "ever" is not in the lyrics: its chord goes with the nearest word that is.
        assertEquals(listOf("C@never", "G@called"), c.on(1, words.lines[1].text))
    }

    @Test fun oneSheetLineForTwoLyricLines() {
        val words = lrc("Paper boats along the harbour wall", "Neon fading into blue", "Slow down")
        val c = make("[Am]Paper boats along the harbour wall, [F]neon fading into [C]blue\n[G]Slow down", words)
        assertEquals(listOf("Am@Paper"), c.on(0, words.lines[0].text))
        assertEquals(listOf("F@Neon", "C@blue"), c.on(1, words.lines[1].text))
        assertEquals(listOf("G@Slow"), c.on(2, words.lines[2].text))
    }

    @Test fun aLongLineFromTheLineBeforeWithItsLastWordOnALineOfItsOwn() {
        // Flemming, Paracetamollen (Mark, 2026-12-26): the sheet line starts at the end of the lyric line before it and
        // leaves its last word for a line of its own. Each chord on its own word, and the word not shown twice.
        val words = lrc("Paper boats along the harbour wall and neon fading into blue", "Slow down, the road will wait for us tonight, my love", "Your coat still on the chair")
        val c = make("[Am]Paper boats along the harbour wall\nAnd neon [F]fading into blue, slow down, the road will [C]wait for us tonight, my\nLove\n[G]Your coat still on the chair", words)
        assertEquals(listOf("Am@Paper", "F@fading"), c.on(0, words.lines[0].text))
        assertEquals(listOf("C@wait"), c.on(1, words.lines[1].text))
        assertTrue(c[1]!!.before.isEmpty() && c[2]!!.before.isEmpty())
    }

    @Test fun aFirstWordOnALineOfItsOwn() {
        val words = lrc("Your coat still on the chair", "Where did the summer go, the harbour lights are out")
        val c = make("[G]Your coat still on the chair\n[C]Where\nDid the [Am]summer go\nThe harbour [F]lights are out", words)
        assertEquals(listOf("C@Where", "Am@summer", "F@lights"), c.on(1, words.lines[1].text))
        assertTrue(c[1]!!.before.isEmpty())
    }

    @Test fun oneSheetLineForTwoLyricLinesAroundAPause() {
        val words = lrc("Paper boats along the harbour wall", "", "Neon fading into blue")
        val c = make("[Am]Paper boats along the harbour wall, [F]neon fading into [C]blue", words)
        assertEquals(listOf("Am@Paper"), c.on(0, words.lines[0].text))
        assertEquals(listOf("F@Neon", "C@blue"), c.on(2, words.lines[2].text))
    }

    @Test fun aPartThatStartsAtTheEndOfTheLineBefore() {
        // The sheet starts the chorus with words the lyrics sing at the end of the verse's last line.
        val words = lrc("The kettle sings on the stove and the morning will", "Open slowly", "Bread and honey")
        val c = make("{comment: Verse}\n[C]The kettle sings on the [G]stove\n\n{comment: Chorus}\n[Am]And the morning will\n[F]Open slowly\n[C]Bread and honey", words)
        assertEquals(listOf("C@The", "G@stove", "Am@and"), c.on(0, words.lines[0].text))
        assertEquals(listOf("F@Open"), c.on(1, words.lines[1].text))
        assertTrue(c[1]!!.before.none { it.kind == ChordKind.Words })
        assertTrue(c[1]!!.before.any { it.kind == ChordKind.Section })
    }

    @Test fun aSungIntroTheSheetSpellsOtherwise() {
        // Train, Hey, Soul Sister (Mark, 2026-12-26): the lyrics sing the intro in three lines the sheet writes as one in
        // other sounds. Its chords go over those lines in order, and it is not shown again as an extra row.
        val words = lrc("La, la", "La-la, la-la", "La-la, la-la", "Paper boats along the harbour wall", "Neon fading into blue")
        val c = make("{comment: Intro}\n[C]La-[G]ay, la-ay-ay-ay-[Am]ay, la-ay-ay-ay-[F]ay\n\n{comment: Verse}\n[C]Paper boats along the harbour [G]wall\n[F]Neon fading into [C]blue", words)
        assertEquals(listOf("C@La,", "G@la"), c.on(0, words.lines[0].text))
        assertEquals(listOf("Am@la-la"), c.on(1, words.lines[1].text))
        assertEquals(listOf("F@la-la"), c.on(2, words.lines[2].text))
        assertEquals(listOf("C@Paper", "G@wall"), c.on(3, words.lines[3].text))
        assertTrue(c.lines.none { l -> l.before.any { it.kind == ChordKind.Words } })
    }

    @Test fun chordsAfterTheLastWordGoOverTheSoundsSungThen() {
        // Smallpools, Lovetap! (Mark, 2026-12-26): chords the sheet writes after a line's last word go over what is sung then,
        // the rest of the line and the line after it that the sheet doesn't have; several on one word over its sounds.
        val words = lrc("Paper boats along the harbour wall, la-la-la", "La-la-la-la", "Lanterns drifting over snow")
        val c = make("[C]Paper boats along the harbour [G]wall [Am] [F] [Am]\n[F]Lanterns drifting over [C]snow", words)
        assertEquals(listOf("C@Paper", "G@wall,", "Am@la-la-la", "F@la-la"), c.on(0, words.lines[0].text))
        assertEquals(listOf("Am@La-la-la-la"), c.on(1, words.lines[1].text))
        assertEquals(listOf("F@Lanterns", "C@snow"), c.on(2, words.lines[2].text))
    }

    @Test fun chordsAfterTheLastWordStayWithoutALineRightAfterThatTheSheetLacks() {
        val stay = listOf("C@Paper", "G@wall,", "Am@end", "F@end", "Am@end")
        // A pause before the next sung line.
        val paused = lrc("Paper boats along the harbour wall, la-la-la", "", "La-la-la-la", "Lanterns drifting over snow")
        val a = make("[C]Paper boats along the harbour [G]wall [Am] [F] [Am]\n[F]Lanterns drifting over [C]snow", paused)
        assertEquals(stay, a.on(0, paused.lines[0].text))
        assertTrue(a[2]!!.chords.isEmpty())
        // The next line is in the sheet, without chords.
        val words = lrc("Paper boats along the harbour wall, la-la-la", "La-la-la-la", "Lanterns drifting over snow")
        val b = make("[C]Paper boats along the harbour [G]wall [Am] [F] [Am]\nLa-la-la-la\n[F]Lanterns drifting over [C]snow", words)
        assertEquals(stay, b.on(0, words.lines[0].text))
        assertTrue(b[1]!!.chords.isEmpty())
        // Only one chord after the last word.
        val c = make("[C]Paper boats along the harbour [G]wall [Am]\n[F]Lanterns drifting over [C]snow", words)
        assertEquals(listOf("C@Paper", "G@wall,", "Am@end"), c.on(0, words.lines[0].text))
        assertTrue(c[1]!!.chords.isEmpty())
    }

    @Test fun otherWordsBesideALineWithoutChordsStay() {
        val words = lrc("Paper boats along the harbour wall", "Neon fading into blue", "Slow down")
        val c = make("[Am]Paper boats along the harbour wall\n[F]Coffee in a paper cup\n[G]Slow down", words)
        assertTrue(c[1]!!.chords.isEmpty())
        assertTrue(c.lines.any { l -> l.before.any { it.kind == ChordKind.Words && it.text.startsWith("Coffee") } })
    }

    @Test fun theSameWordsStayWithTheirOwnLine() {
        val words = lrc("Slow down, slow down", "Slow down, the road will wait")
        val c = make("[C]Slow down, slow [G]down\n[Am]Slow down, the road will [F]wait", words)
        assertEquals(listOf("C@Slow", "G@down"), c.on(0, words.lines[0].text))
        assertEquals(listOf("Am@Slow", "F@wait"), c.on(1, words.lines[1].text))
    }

    @Test fun twoSheetLinesForOneLyricLine() {
        val words = lrc("Slow down, the road will wait", "Stay a little longer")
        val c = make("[C]Slow down\nthe [G]road will wait\n[F]Stay a little [C]longer", words)
        assertEquals(listOf("C@Slow", "G@road"), c.on(0, words.lines[0].text))
        assertEquals(listOf("F@Stay", "C@longer"), c.on(1, words.lines[1].text))
        assertTrue(c[1]!!.before.isEmpty())
    }

    @Test fun partNamesAndChordLinesComeBetweenTheLines() {
        val words = lrc("Your coat still on the chair", "Stay a little longer")
        val c = make("{comment: Intro}\n[G] [D] [Em]\n\n{comment: Verse}\n[Am]Your coat still on the [F]chair\n\n{comment: Chorus}\n[C]Stay a little [G]longer\n{comment: Outro}\n[G] [D]", words)
        assertEquals(listOf(ChordKind.Section, ChordKind.Chords, ChordKind.Section), c[0]!!.before.map { it.kind })
        assertEquals(listOf("Chorus"), c[1]!!.before.map { it.text })
        assertEquals(listOf(ChordKind.Section, ChordKind.Chords), c[1]!!.after.map { it.kind })
        assertEquals(listOf("C@Stay", "G@longer"), c.on(1, words.lines[1].text))
    }

    @Test fun theSheetBreaksTwoSharedLinesElsewhere() {
        // The sheet runs one line on into the next lyric line and puts its last word on a line of its own: that word is the
        // end of the second lyric line, not an extra line.
        val words = lrc("Paper boats along the harbour wall", "Neon fading into blue", "Slow down")
        val c = make("[Am]Paper boats along the harbour [F]wall, neon fading into\n[C]blue\n[G]Slow down", words)
        assertEquals(listOf("Am@Paper", "F@wall"), c.on(0, words.lines[0].text))
        assertEquals(listOf("C@blue"), c.on(1, words.lines[1].text))
        assertTrue(c[1]!!.before.isEmpty() && c[2]!!.before.isEmpty())
    }

    @Test fun commaInTheTimes() {
        val w = Lyrics.parse("[00:01,30]Paper boats\n[00:05.34]Neon fading\n[01:02:50]Slow down")
        assertTrue(w.synced)
        assertEquals(listOf(1_300L, 5_340L, 62_500L), w.lines.map { it.ms })
        assertEquals("Paper boats", w.lines[0].text)
    }

    @Test fun tabLightsUpInItsTurn() {
        // An intro of only tab plays from the start; a tab between two lines in the middle of the gap. Its width is known.
        val words = lrc("Your coat still on the chair", "Stay a little longer")
        val c = make("{comment: Intro}\n{start_of_tab}\ne|-----0-----|\nB|---1---1---|\n{end_of_tab}\n[Am]Your coat still on the [F]chair\n{start_of_tab}\ne|--3--|\n{end_of_tab}\n[C]Stay a little [G]longer", words)
        val intro = c[0]!!.before.filter { it.kind == ChordKind.Tab }
        // Its two lines are one block.
        assertEquals(listOf(0L), intro.map { it.ms })
        assertEquals(2, intro.single().text.lines().size)
        assertEquals(listOf(12_500L), c[1]!!.before.filter { it.kind == ChordKind.Tab }.map { it.ms })
        assertEquals(14, c.tabChars)
    }

    @Test fun aChordAfterTheLastWord() {
        val words = lrc("Your coat still on the chair", "Stay a little longer")
        val c = make("Your coat still on the chair [G]\n[C]Stay a little longer", words)
        assertEquals(words.lines[0].text.length, c[0]!!.chords.single().at)
    }

    @Test fun noTimesNoLaying() {
        val sheet = ChordPro.parse("[G]Tonight the city [D]sleeps")
        val words = Words(listOf(Line(0, "Tonight the city sleeps")), synced = false)
        assertNull(ChordLyrics.make(ChordTimeline.make(sheet, words), words))
    }

    private fun timed(vararg lines: Pair<Long, String>) = Words(lines.map { (ms, t) -> Line(ms, t) }, synced = true)

    @Test fun aSoloTakesThePlaceOfItsPause() {
        // The empty line at 0:15 is the solo: the note makes room, and the solo's chords light up from 0:15.
        val words = timed(10_000L to "Paper boats along the harbour wall", 15_000L to "", 25_000L to "Neon fading into blue")
        val c = make("[Am]Paper boats along the harbour [F]wall\n\n{comment: Solo}\n[G] [D]\n[Em] [C]\n\n[G]Neon fading into [Am]blue", words)
        assertEquals(setOf(1), c.pauses)
        val solo = c[2]!!.before
        assertEquals(listOf(ChordKind.Section, ChordKind.Chords, ChordKind.Chords), solo.map { it.kind })
        // The second row follows halfway to the next line.
        assertEquals(listOf(15_000L, 20_000L), solo.drop(1).map { it.lightsAt })
    }

    @Test fun aTabIntroAndAnOutroTakeTheirPausesToo() {
        val words = timed(0L to "", 8_000L to "Your coat still on the chair", 14_000L to "Stay a little longer", 20_000L to "")
        val c = make("{comment: Intro}\n{start_of_tab}\ne|-----0-----|\nB|---1---1---|\n{end_of_tab}\n[Am]Your coat still on the [F]chair\n[C]Stay a little [G]longer\n{comment: Outro}\n[G] [D]", words)
        assertEquals(setOf(0, 3), c.pauses)
        assertEquals(0L, c[1]!!.before.first { it.kind == ChordKind.Tab }.lightsAt)
        // The outro stands after the last line, which is the pause itself.
        assertEquals(20_000L, c[3]!!.after.first { it.kind == ChordKind.Chords }.lightsAt)
    }

    @Test fun aPauseTheSheetPlaysNothingInKeepsItsNote() {
        val words = timed(10_000L to "Paper boats along the harbour wall", 15_000L to "", 25_000L to "Neon fading into blue")
        assertTrue(make("[Am]Paper boats along the harbour [F]wall\n[G]Neon fading into [Am]blue", words).pauses.isEmpty())
        // A line of words only the sheet has is no instrumental part.
        assertTrue(make("[Am]Paper boats along the harbour [F]wall\n[D]Oh oh oh, so far away\n[G]Neon fading into [Am]blue", words).pauses.isEmpty())
    }
}
