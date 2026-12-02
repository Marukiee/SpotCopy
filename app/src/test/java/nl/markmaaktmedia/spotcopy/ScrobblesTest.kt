package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a listen counts (Last.fm's rule, as PixelPlayer) and how a waiting one is kept. */
class ScrobblesTest {
    @Test fun halfOrFourMinutes() {
        assertFalse(Scrobbles.counts(59_000, 120_000))
        assertTrue(Scrobbles.counts(60_000, 120_000))
        // A long song counts after four minutes, not half of it.
        assertTrue(Scrobbles.counts(240_000, 1_200_000))
        assertFalse(Scrobbles.counts(239_000, 1_200_000))
        // Without a length: thirty seconds.
        assertTrue(Scrobbles.counts(30_000, 0))
        assertFalse(Scrobbles.counts(29_000, 0))
    }

    @Test fun keptAsText() {
        val p = Scrobbles.Pending("nd:ab:cd", 1_700_000_000_000)
        assertEquals(p, Scrobbles.Pending.of(p.code()))
        assertNull(Scrobbles.Pending.of("nonsense"))
    }
}
