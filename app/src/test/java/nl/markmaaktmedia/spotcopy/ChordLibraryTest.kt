package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The chords library: found again after renaming or changing the tags a little, export files read in, chord shapes. */
class ChordLibraryTest {
    private val song = SongKey("Blue Hour", "Odile Brandt Trio", "Blue Hour Sessions", 288_000)
    private val saved = ChordMatch.forSong(ChordPro.parse("{capo: 2}\n[G]The streetlights hum a [D]quiet tune"), song)
    private val entries = listOf(ChordEntry("whatever.cho", "a", ChordPro.parse(ChordPro.format(saved))))

    @Test fun savedSheetCarriesTheSong() {
        val back = entries.first().sheet
        assertEquals("Blue Hour", back.title)
        assertEquals("Blue Hour Sessions", back.album)
        assertEquals(288, back.duration)
        assertEquals(2, back.capo)
        assertEquals("Odile Brandt Trio, Blue Hour.cho", ChordMatch.fileName(song.title, song.artist))
        assertEquals("Odile Brandt Trio, Blue Hour 2.cho", ChordMatch.fileName(song.title, song.artist) { it == "Odile Brandt Trio, Blue Hour.cho" })
    }

    private fun found(title: String, artist: String, album: String = "Blue Hour Sessions") = ChordMatch.sheet(SongKey(title, artist, album, 288_000), entries)

    @Test fun smallTagChangesStillFind() {
        assertNotNull(found("blue hour", "odile brandt trio"))
        assertNotNull(found("Blue Hour (Remastered 2023)", "Odile Brandt Trio"))
        assertNotNull(found("Blue Hour feat. Someone", "Odile Brandt Trio"))
        assertNotNull(found("Blue Houur", "Odile Brandt Trio"))
        assertNotNull(found("Blue Hour", "Odile Brandt"))
        assertNotNull(found("Blue Hour", "Odile Brandt Trio", album = "Live at Night"))
        assertNull(found("Blue Hour", "Kestrel Bay"))
        assertNull(found("Night Signal", "Odile Brandt Trio"))
    }

    @Test fun sameAlbumWins() {
        val live = ChordEntry("live.cho", "b", ChordSheet(title = "Blue Hour", artist = "Odile Brandt Trio", album = "Live at Night", duration = 301, lines = saved.lines))
        assertEquals("b", ChordMatch.sheet(SongKey("Blue Hour", "Odile Brandt Trio", "Live at Night", 301_000), entries + live)?.ref)
        assertEquals("a", ChordMatch.sheet(song, entries + live)?.ref)
    }

    @Test fun exportFiles() {
        val songs = listOf(song, SongKey("Night Signal", "Kestrel Bay", "Midnight Arcade", 212_000))
        assertEquals("Night Signal", ChordMatch.song("Night Signal (Chords)", "Kestrel Bay", songs) { it }?.title)
        val named = ChordImport.read("Kestrel Bay - Night Signal.txt", "[Verse]\nAm      F\nNight signal calling").first()
        assertEquals("Night Signal", named.title)
        assertEquals("Kestrel Bay", named.artist)
        val headed = ChordImport.read("export 12.txt", "Blue Hour Chords by Odile Brandt Trio\n\nG    D\nThe streetlights hum").first()
        assertEquals("Blue Hour", headed.title)
        assertEquals("Odile Brandt Trio", headed.artist)
        val json = """[{"song_name": "Blue Hour", "artist_name": "Odile Brandt Trio", "capo": 2, "tab_view": {"wiki_tab": {"content": "[tab][ch]G[/ch]   [ch]D[/ch]\nThe streetlights hum[/tab]"}}},
            {"title": "Night Signal (Chords)", "artist": "Kestrel Bay", "content": "[Am]Night [F]signal"}]"""
        val list = ChordImport.read("my tabs.json", json)
        assertEquals(2, list.size)
        assertEquals(2, list[0].sheet.capo)
        assertEquals(listOf("G", "D"), list[0].sheet.chords)
        assertEquals("Night Signal", list[1].title)
        assertEquals(listOf("Am", "F"), list[1].sheet.chords)
    }

    @Test fun savedTabsListWithoutChords() {
        val links = ChordImport.read("tabs.json", "[{\"artist\": \"Kestrel Bay\", \"song\": \"Night Signal\", \"url\": \"https://example.com/tab/1\"}]")
        assertEquals(1, links.size)
        assertTrue(links.first().onlyLink)
        assertEquals("Night Signal", links.first().title)
    }

    @Test fun bigImportIsQuick() {
        val songs = (0 until 1000).map { SongKey("Made Up Song $it", "Band ${it % 40}", "Album ${it % 90}", 200_000L + it) } + song
        val index = ChordMatch.SongIndex(songs) { it }
        val started = System.nanoTime()
        val found = (0 until 300).map { n -> index.song("Made Up Song ${n * 3}", "Band ${(n * 3) % 40}") }
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue(found.withIndex().all { (n, s) -> s?.title == "Made Up Song ${n * 3}" })
        assertTrue("took $seconds s", seconds < 3)
        assertEquals("Blue Hour", index.song("Blue Hour (Live)", "Odile Brandt")?.title)
    }

    @Test fun chordOneColumnOffGoesWithTheWord() {
        val sheet = UltimateGuitar.sheet("G                     D\nThe streetlights hum a quiet tune")
        assertEquals(listOf(ChordPart("G", "The streetlights hum a "), ChordPart("D", "quiet tune")), sheet.lines.first().parts)
    }

    @Test fun shapes() {
        assertEquals("x32010", ChordShapes.voicings("C").first().text)
        assertEquals("x24432", ChordShapes.voicings("Bm").first().text)
        assertEquals("200232", ChordShapes.voicings("D/F#").first().text)
        assertTrue(ChordShapes.voicings("Ab").any { it.text == "466544" })
        assertTrue(ChordShapes.voicings("N.C.").isEmpty())
        assertEquals(setOf(6, 9, 0, 4), ChordShapes.notes("F#m7b5")!!.tones.toSet())
        assertEquals(setOf(11, 2, 5, 8), ChordShapes.notes("Bdim7")!!.tones.toSet())
        val names = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B").flatMap { r ->
            listOf("", "m", "7", "m7", "maj7", "sus2", "sus4", "add9", "dim", "6", "9", "m7b5", "/E").map { r + it }
        }
        for (name in names) {
            val shapes = ChordShapes.voicings(name)
            assertTrue(name, shapes.isNotEmpty())
            val notes = ChordShapes.notes(name)!!
            for (v in shapes) {
                val sounding = v.frets.indices.mapNotNull { i -> v.frets[i]?.let { (ChordShapes.tuning[i] + it) % 12 } }
                assertEquals("$name ${v.text}", notes.bass, sounding.first())
                assertTrue("$name ${v.text}", sounding.toSet().containsAll(notes.required))
                assertTrue("$name ${v.text}", (v.frets.filterNotNull().filter { it > 0 }.maxOrNull() ?: 0) - v.lowest <= 3)
            }
        }
    }

    @Test fun versionNames() {
        val ms = 1_764_500_000_000L
        val name = ChordVersions.name(ms)
        assertTrue(name.endsWith(".cho"))
        assertEquals(ms, ChordVersions.date(name))
        val second = ChordVersions.newName(ms, setOf(name))
        assertEquals(name.removeSuffix(".cho") + " 2.cho", second)
        val later = ChordVersions.name(ms + 60_000)
        assertEquals(listOf(later, second, name), ChordVersions.newestFirst(listOf(name, "notes.txt", ".hidden.cho", later, second)))
        assertEquals("Odile Brandt Trio, Blue Hour", ChordVersions.stem("Odile Brandt Trio, Blue Hour.cho"))
        assertEquals(".versies", ChordVersions.FOLDER)
        assertEquals(100, ChordVersions.LIMIT)
    }

    @Test fun sharedCapoAndTransposition() {
        val key = PlayStates.key("Kestrel Bay", "Night Signal")
        assertEquals("kestrel bay|night signal", key)
        assertEquals("speelstand-Maruks-Telefoon-3f2a9c.json", PlayStates.fileName("Maruks Telefoon", "3f2a9c"))
        val mac = mapOf(key to PlayStates.State(2, 0, 1000))
        val phone = mapOf(key to PlayStates.State(0, -2, 2000))
        assertEquals(PlayStates.State(0, -2, 2000), PlayStates.merge(listOf(mac, phone))[key])
        assertEquals(PlayStates.State(0, -2, 2000), PlayStates.merge(listOf(phone, mac))[key])
        val back = PlayStates.decode(PlayStates.encode(mapOf("a|b" to PlayStates.State(null, 4, 5)), "X"))
        assertEquals(PlayStates.State(null, 4, 5), back["a|b"])
        // The Mac's own file, as it writes it, reads the same here.
        val fromMac = PlayStates.decode("""{"device" : "Maruks MacBook Pro", "songs" : {"odile brandt trio|blue hour" : {"capo" : 4, "changed" : 1795994777920, "transpose" : 2}}}""")
        assertEquals(PlayStates.State(4, 2, 1795994777920), fromMac["odile brandt trio|blue hour"])
        // Simplify per song (Mark, 2026-12-26): only written when on, off when missing (as every older file).
        val simple = PlayStates.encode(mapOf("a|b" to PlayStates.State(2, 0, 7, simplify = true), "c|d" to PlayStates.State(null, 1, 8)), "X")
        assertTrue(simple.contains("\"simplify\": true"))
        assertEquals(1, Regex("simplify").findAll(simple).count())
        assertEquals(PlayStates.State(2, 0, 7, simplify = true), PlayStates.decode(simple)["a|b"])
        assertEquals(false, PlayStates.decode(simple)["c|d"]!!.simplify)
        // Only Simplify on, the sheet's own capo and no transposition: kept through writing, reading and merging.
        val plain = PlayStates.State(null, 0, 9, simplify = true)
        assertEquals(plain, PlayStates.merge(listOf(PlayStates.decode(PlayStates.encode(mapOf("e|f" to plain), "X")), mapOf("e|f" to PlayStates.State(null, 0, 3))))["e|f"])
    }
}
