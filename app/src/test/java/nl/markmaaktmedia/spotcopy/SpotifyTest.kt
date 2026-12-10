package nl.markmaaktmedia.spotcopy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyTest {
    @Test fun pkceChallengeAsInTheRfc() {
        // RFC 7636, appendix B.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Spotify.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    private val answer = """
        {"id":"4uLU6hMCjMI75M1A2tKUQC","name":"Song","duration_ms":213573,"track_number":3,
         "artists":[{"name":"One"},{"name":"Two"}],
         "album":{"id":"6eUW0wxWtzkFdaEFsTJto6","name":"Record","release_date":"2021-05-07","artists":[{"name":"One"}],
                  "images":[{"url":"https://i.scdn.co/image/big","width":640},{"url":"https://i.scdn.co/image/mid","width":300},{"url":"https://i.scdn.co/image/small","width":64}]}}
    """.trimIndent()

    @Test fun readsASongFromSpotifysAnswer() {
        val item = Spotify.song(JSONObject(answer))!!
        assertEquals("spotify:track:4uLU6hMCjMI75M1A2tKUQC", item.key)
        assertEquals("Song", item.track.title)
        assertEquals("One;Two", item.track.artist)
        assertEquals(213, item.track.seconds)
        assertEquals(3, item.track.number)
        assertEquals("spotify://track/4uLU6hMCjMI75M1A2tKUQC?ms=213573", item.track.uri)
        assertEquals("spotify:album:6eUW0wxWtzkFdaEFsTJto6", item.album.id)
        assertEquals("2021", item.album.year)
        assertEquals("https://i.scdn.co/image/mid", item.album.cover)
        assertFalse(item.album.local)
        assertTrue(Spotify.isSpotify(item.key))
    }

    @Test fun leavesOutWhatCantPlayOrIsNoSpotifyId() {
        assertNull(Spotify.song(JSONObject(answer).put("is_playable", false)))
        assertNull(Spotify.song(JSONObject(answer).put("id", "abc\" & x")))
        assertNull(Spotify.song(null))
    }

    @Test fun onlySpotifyIdsCount() {
        assertTrue(Spotify.isId("4uLU6hMCjMI75M1A2tKUQC"))
        assertFalse(Spotify.isId("4uLU6hMCjMI75M1A2tKUQ"))
        assertFalse(Spotify.isId("4uLU6hMCjMI75M1A2tKU:C"))
        assertFalse(Spotify.isSpotify("local:12"))
        assertFalse(Spotify.isSpotify(null))
    }
}
