package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song radio and the mixes: only alike artists, and spread. A made-up library. */
class RecommendTest {
    private fun songs(artist: String, genre: String, year: Int, albums: Int = 2, per: Int = 10) = (1..albums).flatMap { a ->
        (1..per).map { n -> Recommend.Song("$artist-$a-$n", artist, "$artist album $a", Recommend.tags(genre), year + a) }
    }

    private val library = songs("Fjord Kids", "Indie Pop", 2011) + songs("Paper Lanterns", "Indie Pop; Indie Folk", 2012) +
        songs("Neon Harbour", "Indie Rock; Indie Pop", 2010) + songs("Cold Tram", "Indie Rock", 2019) +
        songs("The Highway Men", "Rock; Heartland Rock", 1977) + songs("Glitter Club", "Pop", 2015) + songs("Night Brass", "Jazz", 1962)

    @Test fun radioTakesOnlyAlikeArtists() {
        val lib = Recommend.Library(library)
        val radio = Recommend.radio(lib, "Fjord Kids", "Fjord Kids-1-1")
        val artists = radio.map { k -> library.first { it.key == k }.artist }.toSet()
        assertEquals("Fjord Kids-1-1", radio.first())
        assertTrue(artists.containsAll(listOf("Fjord Kids", "Paper Lanterns", "Neon Harbour")))
        // Rock from the seventies and jazz have nothing to do with it.
        assertFalse("The Highway Men" in artists)
        assertFalse("Night Brass" in artists)
        assertEquals(50, radio.size)
    }

    @Test fun neverTheSameArtistWithinThreeSongs() {
        val lib = Recommend.Library(library)
        val radio = Recommend.radio(lib, "Fjord Kids", "Fjord Kids-1-1").map { k -> library.first { it.key == k }.artist }
        // Three songs apart, or as far as there are artists for.
        val gap = minOf(3, radio.toSet().size - 1)
        for (i in radio.indices) for (j in i + 1..minOf(i + gap, radio.lastIndex)) assertTrue("same artist at $i and $j: $radio", radio[i] != radio[j])
        // No artist fills more than a quarter (the seed song not counted), unless there are too few artists for that.
        val counts = radio.drop(1).groupingBy { it }.eachCount()
        val most = maxOf(12, (49 + counts.size - 1) / counts.size)
        assertTrue(counts.toString(), counts.values.all { it <= most })
    }

    @Test fun theServersSimilarArtistsCountMost() {
        // Glitter Club is plain pop; the server says it is like Fjord Kids, so the radio takes it.
        val lib = Recommend.Library(library, similar = mapOf("Fjord Kids" to listOf("Glitter Club")))
        val artists = Recommend.radio(lib, "Fjord Kids", null).map { k -> library.first { it.key == k }.artist }.toSet()
        assertTrue("Glitter Club" in artists)
        assertFalse("The Highway Men" in artists)
    }

    @Test fun playlistsTogetherMakeArtistsAlike() {
        val lib = Recommend.Library(library, playlists = listOf(listOf("Night Brass-1-1", "Cold Tram-1-1"), listOf("Night Brass-2-3", "Cold Tram-2-2")))
        assertTrue(lib.alike("Night Brass", "Cold Tram") > lib.alike("Night Brass", "The Highway Men"))
    }

    @Test fun mixGroupsKeepAlikeArtistsTogether() {
        val lib = Recommend.Library(library)
        val groups = Recommend.groups(lib, listOf("Fjord Kids", "The Highway Men", "Neon Harbour", "Glitter Club", "Paper Lanterns", "Cold Tram", "Night Brass"))
        val indie = groups.first { "Fjord Kids" in it }
        assertTrue(indie.containsAll(listOf("Paper Lanterns", "Neon Harbour")))
        assertFalse("The Highway Men" in indie)
        val mix = Recommend.mix(lib, indie).map { k -> library.first { it.key == k }.artist }
        for (i in 1 until mix.size) assertTrue(mix[i] != mix[i - 1])
    }

    @Test fun spreadKeepsTheGapAsWideAsItCan() {
        // Two artists only: they take turns rather than three in a row.
        val two = (1..6).map { Recommend.Song("a$it", "A", "x") } + (1..6).map { Recommend.Song("b$it", "B", "y") }
        val order = Recommend.spread(two).map { it.artist }
        for (i in 1 until order.size) assertTrue(order[i] != order[i - 1])
    }

    @Test fun genreWordsCountByWhatTheySay() {
        assertEquals(0.5, Recommend.tagAlike("indie pop", "indie rock"), 0.0)
        assertEquals(0.25, Recommend.tagAlike("pop", "indie pop"), 0.0)
        assertEquals(0.0, Recommend.tagAlike("heartland rock", "indie pop"), 0.0)
        val lib = Recommend.Library(library)
        assertTrue(lib.alike("Fjord Kids", "Cold Tram") >= 0.3)
        assertTrue(lib.alike("Fjord Kids", "Glitter Club") < 0.3)
        assertTrue(lib.alike("Fjord Kids", "The Highway Men") < 0.1)
    }

    @Test fun tagsAndYears() {
        assertEquals(setOf("indie rock", "indie pop"), Recommend.tags("Indie-Rock; indie pop"))
        assertEquals(2014, Recommend.year("2014-05-02"))
        assertEquals(null, Recommend.year(""))
    }
}
