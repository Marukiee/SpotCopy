package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AwayAddressTest {
    private val login = "http://192.168.1.10:4533"

    @Test fun bareAddressTakesTheLoginPort() {
        assertEquals("http://100.101.102.103:4533", awayAddress("100.101.102.103", login))
        assertEquals("http://box.tail1234.ts.net:4533", awayAddress(" box.tail1234.ts.net/ ", login))
    }

    @Test fun typedPortOrSchemeStaysAsTyped() {
        assertEquals("http://100.101.102.103:8080", awayAddress("100.101.102.103:8080", login))
        assertEquals("https://box.tail1234.ts.net", awayAddress("https://box.tail1234.ts.net", login))
    }

    @Test fun loginWithoutPortAddsNone() {
        assertEquals("http://100.101.102.103", awayAddress("100.101.102.103", "http://music.example.com"))
        assertEquals("http://100.101.102.103", awayAddress("100.101.102.103", null))
    }

    @Test fun pathStaysAfterThePort() {
        assertEquals("http://100.101.102.103:4533/navidrome", awayAddress("100.101.102.103/navidrome", login))
    }

    @Test fun notAnAddress() {
        assertNull(awayAddress("", login))
        assertNull(awayAddress("http://", login))
    }

    @Test fun routedAddressesMoveOnlyTheBase() {
        val song = "$login/rest/stream.view?u=a&id=1"
        assertEquals("http://100.101.102.103:4533/rest/stream.view?u=a&id=1", SonosAddresses.rebase(song, login, "http://100.101.102.103:4533"))
        assertEquals("content://media/1", SonosAddresses.rebase("content://media/1", login, "http://100.101.102.103:4533"))
    }

    @Test fun changesGoAgainOnlyWhenTheyCantHaveArrived() {
        assertTrue(unsent(java.net.ConnectException("Failed to connect to /192.168.1.10:4533")))
        assertTrue(unsent(java.net.UnknownHostException("box.tail1234.ts.net")))
        assertTrue(unsent(java.net.SocketTimeoutException("failed to connect to /192.168.1.10 (port 4533) after 10000ms")))
        assertTrue(unsent(java.io.IOException("wrapped", java.net.NoRouteToHostException())))
        // Sent, but the answer didn't come: the server may have made the change.
        assertFalse(unsent(java.net.SocketTimeoutException("timeout")))
        assertFalse(unsent(java.net.SocketTimeoutException("Read timed out")))
        assertFalse(unsent(java.io.IOException("unexpected end of stream")))
    }
}
