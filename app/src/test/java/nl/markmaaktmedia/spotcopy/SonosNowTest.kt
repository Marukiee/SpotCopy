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

    /** A speaker's queue as a Browse of Q:0 gives it, after the call unescaped it once: res still escaped inside the DIDL. */
    @Test fun theSpeakersOwnQueue() {
        val result = "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">" +
            "<item id=\"Q:0/1\" parentID=\"Q:0\" restricted=\"true\"><res protocolInfo=\"http-get:*:audio/flac:*\" duration=\"0:03:21\">" +
            "http://nd.local:4533/rest/stream?u=x&amp;t=y&amp;s=z&amp;id=abc_1&amp;format=raw</res>" +
            "<upnp:albumArtURI>/getaa?s=1&amp;u=x</upnp:albumArtURI><dc:title>Night Signal</dc:title><dc:creator>Kestrel Bay</dc:creator>" +
            "<upnp:album>Harbour Lights</upnp:album></item>" +
            "<item id=\"Q:0/2\" parentID=\"Q:0\"><res>x-file-cifs://nas/b.flac</res><dc:title>Salt &amp; Smoke</dc:title></item></DIDL-Lite>"
        val songs = SpeakerNow.queueItems(result, "10.0.0.5:1400")
        assertEquals(2, songs.size)
        assertEquals("http://nd.local:4533/rest/stream?u=x&t=y&s=z&id=abc_1&format=raw", songs[0].uri)
        assertEquals("Night Signal", songs[0].title)
        assertEquals("Kestrel Bay", songs[0].artist)
        assertEquals("Harbour Lights", songs[0].album)
        assertEquals("http://10.0.0.5:1400/getaa?s=1&u=x", songs[0].art)
        assertEquals(201_000L, songs[0].durationMs)
        assertEquals("Salt & Smoke", songs[1].title)
        assertEquals(0L, songs[1].durationMs)
        assertEquals("abc_1", SpeakerNow.streamId(songs[0].uri))
        assertNull(SpeakerNow.streamId(songs[1].uri))
    }

    @Test fun whereInTheQueue() {
        val now = SpeakerNow.parse(mapOf("CurrentTransportState" to "PLAYING"), mapOf("Track" to "3", "TrackMetaData" to meta("Orbit")), mapOf("CurrentURI" to "x-rincon-queue:R#0"), "h")!!
        assertEquals(3, now.track)
    }

    /** A speaker may hand a stream back escaped or in another order: the song id decides, else the path. */
    @Test fun theSameStreamAsSent() {
        val sent = "http://nd:4533/rest/stream?u=x&t=y&id=abc_1&format=raw"
        assertTrue(SpeakerNow.sameStream(sent, "http://nd:4533/rest/stream?id=abc_1&amp;u=x&amp;t=y&amp;format=raw"))
        assertFalse(SpeakerNow.sameStream(sent, "http://nd:4533/rest/stream?u=x&t=y&id=abc_2&format=raw"))
        assertFalse(SpeakerNow.sameStream(sent, "x-file-cifs://nas/a.flac"))
        assertTrue(SpeakerNow.sameStream("http://10.0.0.9:48765/song/42", "http://10.0.0.9:48765/song/42"))
        assertFalse(SpeakerNow.sameStream("http://10.0.0.9:48765/song/42", "http://10.0.0.9:48765/song/43"))
        assertTrue(SpeakerNow.sameStream(sent, ""))
    }

    @Test fun shuffleAndRepeatAsSonosNamesThem() {
        for (shuffle in listOf(false, true)) for (repeat in 0..2) {
            val mode = SpeakerNow.playMode(shuffle, repeat)
            assertEquals(shuffle, SpeakerNow.shuffleOf(mode))
            assertEquals(repeat, SpeakerNow.repeatOf(mode))
        }
        assertEquals("NORMAL", SpeakerNow.playMode(false, 0))
        assertEquals("SHUFFLE", SpeakerNow.playMode(true, 2))
    }

    /** Taking over a change in the speaker's queue: each of its songs must be one this app sent. */
    @Test fun aSongThisAppSent() {
        val sent = "http://nd:4533/rest/stream?u=x&t=y&id=abc_1&format=raw"
        assertTrue(SpeakerNow.sameTrack(sent, "http://nd:4533/rest/stream?id=abc_1&amp;u=x"))
        assertFalse(SpeakerNow.sameTrack(sent, "http://nd:4533/rest/stream?id=abc_2&u=x"))
        assertFalse(SpeakerNow.sameTrack(sent, ""))
        assertFalse(SpeakerNow.sameTrack(sent, "x-file-cifs://nas/other.flac"))
        assertTrue(SpeakerNow.sameTrack("http://10.0.0.9:48765/song/42", "http://10.0.0.9:48765/song/42"))
        assertFalse(SpeakerNow.sameTrack("http://10.0.0.9:48765/song/42", "http://10.0.0.9:48765/song/43"))
    }

    /** The same library song put there by another app on the same Navidrome is someone else's music. */
    @Test fun theSameSongFromAnotherApp() {
        val mine = "http://nd:4533/rest/stream.view?u=mark&t=aa&s=salt1&v=1.16.1&c=SpotCopy&f=json&id=abc_1&format=raw"
        assertFalse(SpeakerNow.sameTrack(mine, "http://nd:4533/rest/stream?u=mark&t=bb&s=salt2&v=1.16.1&c=PixelPlayer&id=abc_1&format=raw"))
        assertFalse(SpeakerNow.sameTrack(mine, "http://nd:4533/rest/stream.view?u=mark&t=cc&s=salt3&v=1.16.1&c=SpotCopy&f=json&id=abc_1&format=raw"))
        assertTrue(SpeakerNow.sameTrack(mine, "http://nd:4533/rest/stream.view?id=abc_1&amp;format=raw&amp;u=mark&amp;t=aa&amp;s=salt1&amp;v=1.16.1&amp;c=SpotCopy&amp;f=json"))
    }
}
