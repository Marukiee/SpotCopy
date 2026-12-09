package nl.markmaaktmedia.spotcopy

/** The orders Shuffle plays a queue in, plain Kotlin and tested on the computer. */
object Shuffle {
    /**
     * "Fewer repeats": each song is drawn with its [weight], so a song with a small weight tends to end up late (weighted
     * random order, Efraimidis and Spirakis). Each song is drawn once, before sorting: drawn again at every comparison,
     * the sort found its own order contradicting itself and stopped the app, now and then with a long list (Mark,
     * 2026-12-09: Shuffle on Liked Songs crashed).
     */
    fun weighted(songs: List<Int>, weight: (Int) -> Double, random: () -> Double = Math::random): List<Int> =
        songs.map { it to Math.pow(random(), 1 / weight(it)) }.sortedByDescending { it.second }.map { it.first }

    /**
     * A song's weight: from the last hour 0.01, today about 0.05, two weeks ago or never 1; songs you play a lot count
     * as heard recently too, so it works from the start. [lastPlayed] and [now] in seconds.
     */
    fun weight(lastPlayed: Long?, plays: Int, now: Long): Double {
        val days = if (lastPlayed == null) 99.0 else (now - lastPlayed) / 86400.0
        return (if (days < 1.0 / 24) 0.01 else 0.02 + 0.98 * (days / 14).coerceAtMost(1.0)) / (1 + 0.15 * plays)
    }
}
