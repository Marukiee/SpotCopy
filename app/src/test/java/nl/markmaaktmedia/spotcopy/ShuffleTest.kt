package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuffleTest {
    /** Mark, 2026-12-09: Shuffle on a long Liked Songs crashed the app now and then. Every song once, also for long lists. */
    @Test fun aLongListShufflesWithoutCrashing() {
        val songs = (0 until 1000).toList()
        repeat(200) {
            val order = Shuffle.weighted(songs, { i -> 0.02 + (i % 50) / 50.0 })
            assertEquals(songs, order.sorted())
        }
    }

    /** Songs heard just now end up late more often than songs never heard. */
    @Test fun justHeardComesLater() {
        val now = 1_000_000_000L
        val weights = mapOf(0 to Shuffle.weight(now - 60, 0, now), 1 to Shuffle.weight(null, 0, now))
        var heardLast = 0
        repeat(2000) { if (Shuffle.weighted(listOf(0, 1), { weights.getValue(it) }).last() == 0) heardLast++ }
        assertTrue("just heard was last $heardLast of 2000 times", heardLast > 1800)
    }
}
