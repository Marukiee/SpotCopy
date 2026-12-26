package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lyrics from LRCLIB picked as SpotCopy for Mac does (made-up songs). */
class LrcLibTest {
    private val lines = "[00:15.35] Paper boats along the harbour wall\n[00:19.08] Lanterns drifting over snow"

    @Test fun namesAndLengths() {
        assertEquals("Blue Hour!", LrcLib.clean("Blue Hour! (Live) [2024 Remaster]"))
        assertEquals(LrcLib.key("Blåtimme!"), LrcLib.key("blåtimme"))
        assertNotEquals(LrcLib.key("Blåtimme"), LrcLib.key("Blatimme"))
        // The same name written with a separate ring still counts as the same.
        assertEquals(LrcLib.key("Bla\u030Atimme"), LrcLib.key("Blåtimme"))
        assertEquals(5.0, LrcLib.tolerance(212.0, synced = true), 0.0)
        assertEquals(8.0, LrcLib.tolerance(500.0, synced = true), 0.0)
        assertEquals(12.0, LrcLib.tolerance(300.0, synced = false), 0.0)
    }

    @Test fun theSyncedEntryOfTheRightLengthWins() {
        val entries = listOf(
            LrcLib.Entry(1, "Blue Hour", "Odile Brandt", duration = 240.0, syncedLyrics = lines),
            LrcLib.Entry(2, "Blue Hour", "Odile Brandt", duration = 213.0, plainLyrics = "Paper boats"),
            LrcLib.Entry(3, "Blue Hour", "Odile Brandt", duration = 212.0, syncedLyrics = lines),
            LrcLib.Entry(4, "Blue Hour (Acoustic)", "Odile Brandt", duration = 212.0, syncedLyrics = lines),
            LrcLib.Entry(5, "Blue Hour", "Someone Else", duration = 212.0, syncedLyrics = lines),
            LrcLib.Entry(6, "Blue Hour", "Odile Brandt", duration = 212.0, instrumental = true),
        )
        assertEquals(3L, LrcLib.best(entries, "Blue Hour", "Odile Brandt", null, 212.0)?.id)
        // A synced entry of another length is passed over, plain of the right length used.
        assertEquals(2L, LrcLib.best(entries.take(2), "Blue Hour", "Odile Brandt", null, 212.0)?.id)
        assertEquals(3L, LrcLib.best(entries, "Blue Hour", "Odile Brandt, Kestrel Bay", null, 212.0)?.id)
        assertNull(LrcLib.best(entries, "Blue Hour", "Nobody", null, 212.0))
    }

    @Test fun theSongsOwnAlbumBeforeTheClosestLength() {
        // Acda en De Munnik, Het geeft niet (Mark, 2026-12-26): another release as long, timed otherwise.
        val releases = listOf(
            LrcLib.Entry(1, "Blue Hour", "Odile Brandt", "Odile Brandt", 185.0, syncedLyrics = lines),
            LrcLib.Entry(2, "Blue Hour", "Odile Brandt", "All Singles 1996 - 2013 (CD1)", 183.0, syncedLyrics = lines),
            LrcLib.Entry(3, "Blue Hour", "Odile Brandt", "All singles 1996 - 2013", 240.0, syncedLyrics = lines),
        )
        assertEquals(2L, LrcLib.best(releases, "Blue Hour", "Odile Brandt", "All singles 1996 - 2013", 185.0)?.id)
        assertEquals(1L, LrcLib.best(releases, "Blue Hour", "Odile Brandt", "Elsewhere", 185.0)?.id)
        assertNull(LrcLib.best(listOf(releases[2]), "Blue Hour", "Odile Brandt", "All singles 1996 - 2013", 185.0))
        // Synced comes before the own album's plain lyrics.
        val plainOwn = LrcLib.Entry(4, "Blue Hour", "Odile Brandt", "All singles 1996 - 2013", 185.0, plainLyrics = "Paper boats")
        assertEquals(1L, LrcLib.best(listOf(plainOwn, releases[0]), "Blue Hour", "Odile Brandt", "All singles 1996 - 2013", 185.0)?.id)
    }

    @Test fun readsLrclibsAnswer() {
        val json = """[{"id":5,"trackName":"Blue Hour","artistName":"Odile Brandt","albumName":null,"duration":185.0,"instrumental":false,"plainLyrics":"Paper boats","syncedLyrics":null},{"id":6,"trackName":"Blue Hour","artistName":"Odile Brandt","albumName":"Elsewhere","duration":184,"instrumental":false,"plainLyrics":null,"syncedLyrics":"$lines"}]"""
            .replace("\n", "\\n")
        val entries = LrcLib.entries(json)
        assertEquals(listOf(5L, 6L), entries.map { it.id })
        assertNull(entries[0].albumName)
        assertNull(entries[0].syncedLyrics)
        assertEquals("Paper boats", entries[0].text)
        assertEquals(184.0, entries[1].duration!!, 0.0)
        assertEquals(lines, entries[1].text)
        assertEquals(emptyList<LrcLib.Entry>(), LrcLib.entries("not json"))
    }
}
