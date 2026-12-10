package nl.markmaaktmedia.spotcopy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The hellos PixelPlayer sends (SERVER-IN-HELLO.md), written as Android writes JSON ("/" as "\/"). */
class ServerOfferTest {
    private val a = """{"t":"hello","v":1,"name":"Xperia 1 VI","role":"player","caps":["own"],"server":{"url":"https:\/\/music.example.com","user":"listener","home":"http:\/\/192.168.1.10:4533","cover":"https:\/\/covers.example.com"}}"""
    private val b = """{"t":"hello","v":1,"name":"Xperia 1 VI","role":"player","caps":["own"],"server":{"url":"https:\/\/music.example.com","user":"listener"}}"""
    private val c = """{"t":"hello","v":1,"name":"Xperia 1 VI","role":"player","caps":["own"]}"""

    @Test
    fun fullOffer() {
        val o = ServerOffer.from(JSONObject(a), "Xperia 1 VI")!!
        assertEquals(ServerOffer("Xperia 1 VI", "https://music.example.com", "listener", "http://192.168.1.10:4533", "https://covers.example.com"), o)
    }

    @Test
    fun onlyAddressAndUser() {
        assertEquals(ServerOffer("Xperia 1 VI", "https://music.example.com", "listener", null, null), ServerOffer.from(JSONObject(b), "Xperia 1 VI"))
    }

    @Test
    fun olderPhoneOffersNothing() = assertNull(ServerOffer.from(JSONObject(c), "Xperia 1 VI"))

    @Test
    fun unsafeOffersAreThrownAway() {
        fun with(url: String, user: String = "listener") = ServerOffer.from(JSONObject().put("server", JSONObject().put("url", url).put("user", user)), "P")
        assertNull(with("https://listener:secret@music.example.com"))
        assertNull(with("https://music.example.com/?token=abc"))
        assertNull(with("https://music.example.com/#x"))
        assertNull(with("ftp://music.example.com"))
        assertNull(with("https://music example.com"))
        assertNull(with("https://music.example.com\u0000"))
        assertNull(with("https://" + "a".repeat(300)))
        assertNull(with("https://"))
        assertNull(with("https://music.example.com", ""))
        assertNull(with("https://music.example.com", "x".repeat(101)))
        assertEquals("http://192.168.1.10:4533", with("http://192.168.1.10:4533/")?.url)
    }

    @Test
    fun coverOverHttpIsLeftOut() {
        val o = ServerOffer.from(JSONObject().put("server", JSONObject().put("url", "https://music.example.com").put("user", "l").put("cover", "http://covers.example.com")), "P")!!
        assertNull(o.cover)
    }
}
