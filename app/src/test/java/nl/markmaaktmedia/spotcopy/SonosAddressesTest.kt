package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same checks as the Mac app's SonosChecks for its SonosAddresses, so both apps send the speakers the same. */
class SonosAddressesTest {
    @Test fun rebase() {
        assertEquals("http://home:4533/rest/stream?id=1", SonosAddresses.rebase("http://h:4533/rest/stream?id=1", "http://h:4533", "http://home:4533"))
        assertEquals("http://h:45330/rest/stream?id=1", SonosAddresses.rebase("http://h:45330/rest/stream?id=1", "http://h:4533", "http://home:4533"))
    }

    @Test fun normalize() {
        assertEquals("http://music.local:4533", SonosAddresses.normalize("  Music.Local:4533/ "))
        assertEquals("https://example.com", SonosAddresses.normalize("HTTPS://Example.com:443/"))
        assertEquals("http://music.local/navidrome", SonosAddresses.normalize("http://music.local/navidrome/"))
        assertNull(SonosAddresses.normalize(""))
        assertNull(SonosAddresses.normalize(":4533"))
        assertNull(SonosAddresses.normalize("ftp://x"))
    }

    @Test fun coverAddress() {
        assertEquals("https://covers.example.com", SonosAddresses.normalizeCover("covers.example.com"))
        assertNull(SonosAddresses.normalizeCover("http://covers.example.com"))
        assertNull(SonosAddresses.normalizeCover(""))
        assertEquals("https://music.example.com", SonosAddresses.suggestCoverAddress("https://music.example.com/"))
        assertNull(SonosAddresses.suggestCoverAddress("http://music.example.com"))
        assertNull(SonosAddresses.suggestCoverAddress("https://box.tail1234.ts.net"))
    }

    @Test fun tailscale() {
        assertTrue(SonosAddresses.isTailscaleHost("100.64.0.1"))
        assertTrue(SonosAddresses.isTailscaleHost("100.127.255.255"))
        assertTrue(SonosAddresses.isTailscaleHost("box.tail1234.TS.NET"))
        assertFalse(SonosAddresses.isTailscaleHost("100.128.0.1"))
        assertFalse(SonosAddresses.isTailscaleHost("music.local"))
    }

    @Test fun streamsAndCovers() {
        val remote = SonosAddresses.Settings("http://100.100.1.2:4533/", home = "music.local:4533")
        val stream = "http://100.100.1.2:4533/rest/stream?u=a&id=s1"
        val cover = "http://100.100.1.2:4533/rest/getCoverArt?u=a&id=al-1&size=500"
        assertEquals("http://music.local:4533/rest/stream?u=a&id=s1", SonosAddresses.streamForSonos(stream, remote))
        assertEquals("http://music.local:4533/rest/getCoverArt?u=a&id=al-1&size=500", SonosAddresses.coverForSonos(cover, remote))
        assertEquals("https://covers.example.com/rest/getCoverArt?u=a&id=al-1&size=500", SonosAddresses.coverForSonos(cover, remote.copy(cover = "covers.example.com")))
        val plain = SonosAddresses.Settings("http://music.local:4533")
        assertEquals("http://music.local:4533/rest/stream?id=1", SonosAddresses.streamForSonos("http://music.local:4533/rest/stream?id=1", plain))
    }

    /** Logged in over https already: covers need no setting (Android works this out each time; the Mac fills it in at login). */
    @Test fun anHttpsLoginIsTheCoverAddress() {
        val https = SonosAddresses.Settings("https://music.example.com")
        assertEquals("https://music.example.com/rest/getCoverArt.view?id=1", SonosAddresses.coverForSonos("https://music.example.com/rest/getCoverArt.view?id=1", https))
        val typed = SonosAddresses.Settings("http://192.168.1.10:4533", cover = "https://covers.example.com")
        assertEquals("https://covers.example.com/rest/getCoverArt.view?id=1", SonosAddresses.coverForSonos("http://192.168.1.10:4533/rest/getCoverArt.view?id=1", typed))
    }
}
