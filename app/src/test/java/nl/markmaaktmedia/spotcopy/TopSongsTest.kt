package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Test

class TopSongsTest {
    private data class Song(val key: String, val title: String, val plays: Int)

    private fun order(songs: List<Song>, top: List<TopSongs.Top>) =
        popularOrder(songs, top, { it.key }, { it.title }, { it.plays }).map { songs[it].title }

    private val songs = listOf(
        Song("nd:1", "Glasshouse", 3), Song("nd:2", "Slow Bloom", 9), Song("local:7", "Fern", 0), Song("nd:4", "Moth", 1),
    )

    /** Without the server's order it is your plays alone, most first, as before. */
    @Test fun withoutTopItIsYourPlays() = assertEquals(listOf("Slow Bloom", "Glasshouse", "Moth", "Fern"), order(songs, emptyList()))

    /** The server's top songs first in its order, then the rest by your plays. */
    @Test fun topSongsFirstThenYourPlays() =
        assertEquals(listOf("Moth", "Glasshouse", "Slow Bloom", "Fern"), order(songs, listOf(TopSongs.Top("nd:4", "moth"), TopSongs.Top("nd:1", "glasshouse"))))

    /** A copy on this phone is found by its title, without case or accents; a top song not in the library is skipped. */
    @Test fun aCopyOnThePhoneIsFoundByTitle() =
        assertEquals(listOf("Fern", "Slow Bloom", "Glasshouse", "Moth"), order(songs, listOf(TopSongs.Top("nd:99", "not here"), TopSongs.Top("nd:3", foldWords("FÉRN").joinToString(" ")))))

    /** One song in the library takes one place, also when the server names it twice. */
    @Test fun eachSongOnce() =
        assertEquals(listOf("Moth", "Slow Bloom", "Glasshouse", "Fern"), order(songs, listOf(TopSongs.Top("nd:4", "moth"), TopSongs.Top("nd:4", "moth"))))
}
