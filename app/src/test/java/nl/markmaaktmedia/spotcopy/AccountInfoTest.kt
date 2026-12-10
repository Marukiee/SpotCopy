package nl.markmaaktmedia.spotcopy

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountInfoTest {
    @Test
    fun navidromesOwnStandInIsNoPhoto() {
        assertNull(gravatarOf("http://music.local:4533/rest/getAvatar.view?u=listener&username=listener".toHttpUrl()))
        assertNull(gravatarOf("https://music.example.com/rest/getAvatar?username=listener".toHttpUrl()))
    }

    @Test
    fun gravatarIsAskedWithoutItsLogo() {
        val url = gravatarOf("https://www.gravatar.com/avatar/abc123?s=256&d=identicon".toHttpUrl())!!
        assertEquals("404", url.queryParameter("d"))
        assertEquals(listOf("404"), url.queryParameterValues("d"))
        assertEquals("256", url.queryParameter("s"))
        assertEquals("www.gravatar.com", url.host)
    }

    @Test
    fun formatLineSaysWhatIsKnown() {
        assertEquals("FLAC · 1011 kbps · 44.1 kHz", formatLine("flac", 1011, 44100))
        assertEquals("MP3 · 320 kbps · 48 kHz", formatLine("mp3", 320, 48000))
        assertEquals("OPUS", formatLine("opus", null, 0))
        assertNull(formatLine("", 0, null))
    }
}
