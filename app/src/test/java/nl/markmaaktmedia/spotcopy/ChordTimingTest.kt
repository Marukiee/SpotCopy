package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chord sheet laid along the synced lyrics when the two don't say exactly the same: other spellings, other line breaks,
 * a chorus written once, ad-libs, lines only one of them has, and a sheet of another song. All made up.
 */
class ChordTimingTest {
    private fun lrc(vararg lines: String) = Words(lines.mapIndexed { i, t -> Line(10_000L + i * 5_000L, t) }, synced = true)
    private fun ChordTimeline.time(text: String, occurrence: Int = 0) = rows.filter { it.line.text == text }.drop(occurrence).firstOrNull()?.ms

    @Test fun otherSpellings() {
        val sheet = ChordPro.parse("[G]Tonite the city [D]sleeps\n[Em]I'm gonna leave the [C]light on for you\nThe [G]color of the [D]morning\n'Cause you [C]never called")
        val t = ChordTimeline.make(sheet, lrc("Tonight the city sleeps", "I'm going to leave the light on for you", "The colour of the morning", "Because you never called"))
        assertEquals(10_000L, t.time("Tonite the city sleeps"))
        assertEquals(15_000L, t.time("I'm gonna leave the light on for you"))
        assertEquals(20_000L, t.time("The color of the morning"))
        assertEquals(25_000L, t.time("'Cause you never called"))
        assertEquals(4, t.matched)
        assertEquals(1.0, ChordTimeline.likeness(listOf("mornin", "colour"), listOf("morning", "color")), 0.0)
        assertEquals(0.0, ChordTimeline.likeness(listOf("blue"), listOf("true")), 0.0)
    }

    @Test fun otherLineBreaks() {
        val sheet = ChordPro.parse("[Am]Paper boats along the harbour wall, [F]neon fading into blue\n[C]Slow down\nthe [G]road will wait")
        val t = ChordTimeline.make(sheet, lrc("Paper boats along the harbour wall", "Neon fading into blue", "Slow down, the road will wait"))
        assertEquals(10_000L, t.time("Paper boats along the harbour wall, neon fading into blue"))
        assertEquals(20_000L, t.time("Slow down"))
        assertTrue(t.time("the road will wait")!! > 20_000L)
    }

    @Test fun chorusWrittenOnceAdLibsAndRemarks() {
        val sheet = ChordPro.parse(
            "{comment: Verse}\n[Am]Your coat still on the [F]chair\nThe [C]radio is [G]low\n\n{comment: Chorus}\n[C]Stay a little [G]longer\n" +
                "Be[Am]fore the lights come [F]on\n\n{comment: Verse 2}\nAnd [Am]everything is [G]slow\n(repeat chorus)",
        )
        val t = ChordTimeline.make(sheet, lrc("Your coat still on the chair", "The radio is low", "Stay a little longer", "Before the lights come on",
            "(Oh, oh)", "And everything is slow", "Stay a little longer", "Before the lights come on"))
        assertEquals(20_000L, t.time("Stay a little longer"))
        assertEquals(40_000L, t.time("Stay a little longer", 1))
        assertEquals(2, t.rows.count { it.line == ChordLine.section("Chorus") })
        assertTrue(t.rows.any { it.line.text == "(Oh, oh)" && it.ms == 30_000L && it.line.chords.isEmpty() })
        assertEquals(35_000L, t.time("And everything is slow"))
        assertTrue(t.rows.any { it.line.text == "(repeat chorus)" })
    }

    @Test fun partLeftOutOfTheSheet() {
        val sheet = ChordPro.parse("[G]The streetlights hum a [D]quiet tune\n[Em]The city folds into the [C]blue\n{comment: Verse 2: as verse 1}\n[C]Stay a little [G]longer")
        val t = ChordTimeline.make(sheet, lrc("The streetlights hum a quiet tune", "The city folds into the blue", "Two coffees going cold", "Your coat still on the chair", "Stay a little longer"))
        assertEquals(20_000L, t.time("Two coffees going cold"))
        assertEquals(30_000L, t.time("Stay a little longer"))
        assertTrue(t.synced)
    }

    @Test fun partsInAnotherOrder() {
        val t = ChordTimeline.make(ChordPro.parse("[C]Stay a little [G]longer\n[G]The streetlights hum a [D]quiet tune"), lrc("The streetlights hum a quiet tune", "Stay a little longer"))
        assertEquals(15_000L, t.time("Stay a little longer"))
        assertEquals(1, t.rows.count { it.line.text == "Stay a little longer" })
    }

    @Test fun sheetOfAnotherSong() {
        val other = ChordPro.parse("[Am]Paper boats along the harbour wall\n[F]Neon fading into blue\n[C]Slow down, the road will wait")
        val t = ChordTimeline.make(other, lrc("Tonight the city sleeps", "I'm going to leave the light on", "The colour of the morning"))
        assertFalse(t.synced)
        assertEquals(other.lines.size, t.rows.size)
    }

    @Test fun withoutSyncedLyrics() {
        val sheet = ChordPro.parse("[G]Here in the blue hour")
        assertFalse(ChordTimeline.make(sheet, Words(listOf(Line(0, "Here in the blue hour")), synced = false)).synced)
        assertFalse(ChordTimeline.make(sheet, null).synced)
    }
}
