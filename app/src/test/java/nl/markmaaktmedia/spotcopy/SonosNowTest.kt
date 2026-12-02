package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What another app plays on a speaker, read from its answers. Made-up songs. */
class SonosNowTest {
    private fun meta(title: String, artist: String = "", album: String = "", art: String = "", stream: String = "") =
        "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\"><item id=\"-1\" parentID=\"-1\"><res protocolInfo=\"x\">x</res>" +
            (if (stream.isNotEmpty()) "<r:streamContent>$stream</r:streamContent>" else "") +
            "<dc:title>$title</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            (if (artist.isNotEmpty()) "<dc:creator>$artist</dc:creator>" else "") +
            (if (album.isNotEmpty()) "<upnp:album>$album</upnp:album>" else "") +
            (if (art.isNotEmpty()) "<upnp:albumArtURI>$art</upnp:albumArtURI>" else "") + "</item></DIDL-Lite>"

    @Test fun aSongFromTheSonosQueue() {
        val now = SpeakerNow.parse(
            mapOf("CurrentTransportState" to "PLAYING"),
            mapOf("TrackMetaData" to meta("Night Signal", "Kestrel Bay", "Harbour Lights", "/getaa?s=1&amp;u=x"), "TrackDuration" to "0:03:21", "RelTime" to "0:01:05", "TrackURI" to "x-file-cifs://nas/a.flac"),
            mapOf("CurrentURI" to "x-rincon-queue:RINCON_1#0"), "10.0.0.5:1400",
        )!!
        assertEquals(SpeakerNow.State.Playing, now.state)
        assertEquals(SpeakerNow.Source.Queue, now.source)
        assertEquals("Night Signal", now.title)
        assertEquals("Kestrel Bay", now.artist)
        assertEquals("Harbour Lights", now.album)
        assertEquals("http://10.0.0.5:1400/getaa?s=1&u=x", now.art)
        assertEquals(201_000L, now.durationMs)
        assertEquals(65_000L, now.positionMs)
        assertEquals("Night Signal · Kestrel Bay", now.line)
    }

    @Test fun pausedSpotifyAndTheRadio() {
        val paused = SpeakerNow.parse(mapOf("CurrentTransportState" to "PAUSED_PLAYBACK"), mapOf("TrackMetaData" to meta("Copper Moon", "Ruby Ash")),
            mapOf("CurrentURI" to "x-sonos-vli:RINCON_1:2,spotify:abc"), "h")!!
        assertEquals(SpeakerNow.Source.Spotify, paused.source)
        assertEquals("Paused · Copper Moon", paused.line)
        // The station in the title, the song in streamContent as "Artist - Title".
        val radio = SpeakerNow.parse(mapOf("CurrentTransportState" to "PLAYING"), mapOf("TrackMetaData" to meta("Station Nine", stream = "Ruby Ash - Copper Moon")),
            mapOf("CurrentURI" to "x-sonosapi-stream:s123?sid=254"), "h")!!
        assertEquals(SpeakerNow.Source.Radio, radio.source)
        assertEquals("Copper Moon", radio.title)
        assertEquals("Ruby Ash", radio.artist)
    }

    @Test fun theTvHasNoSongAndAStoppedSpeakerIsIdle() {
        val tv = SpeakerNow.parse(mapOf("CurrentTransportState" to "PLAYING"), mapOf("TrackMetaData" to "NOT_IMPLEMENTED"), mapOf("CurrentURI" to "x-sonos-htastream:RINCON_1:spdif"), "h")!!
        assertEquals("TV", tv.line)
        assertTrue(tv.hasContent)
        val idle = SpeakerNow.parse(mapOf("CurrentTransportState" to "STOPPED"), emptyMap(), emptyMap(), "h")!!
        assertFalse(idle.hasContent)
        assertNull(SpeakerNow.parse(emptyMap(), emptyMap(), emptyMap(), "h"))
    }

    @Test fun escapedTitlesAndOddCovers() {
        val now = SpeakerNow.parse(mapOf("CurrentTransportState" to "PLAYING"), mapOf("TrackMetaData" to meta("Salt &amp; Smoke", art = "ftp://x/y.jpg")), emptyMap(), "h")!!
        assertEquals("Salt & Smoke", now.title)
        assertNull(now.art)
    }
}
