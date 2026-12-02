package nl.markmaaktmedia.spotcopy

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * What goes with what, for song radio and the mixes, from your own library (Mark, 2026-12-02: a Kakkmaddafakka radio had
 * Bruce Springsteen in it, and lists often had the same artist several times in a row).
 *
 * Two artists are alike by their genres (the same tags count most, a shared word such as "indie" a little), their time
 * (albums from the same years), how often you put them in the same playlists, and the server's similar artists (Navidrome
 * asks Last.fm), which count most. A radio takes only alike artists: when there are few, more of the seed artist's own
 * songs rather than unrelated ones. Every list is spread: the same artist never within three songs, the same album not
 * within five, and no artist more than a quarter of a long list. Plain Kotlin, tested on the computer; the same rules for
 * every app (Mac, PixelPlayer).
 */
object Recommend {
    /** A song as the rules see it. [artist] is who it is by (the album's artist); [genres] its album's genre tags. */
    data class Song(
        val key: String, val artist: String, val album: String, val genres: Set<String> = emptySet(), val year: Int? = null,
        val plays: Int = 0, val liked: Boolean = false,
    )

    /** "Indie Rock; Indie Pop" and "indie-rock/pop" as tags ("indie rock", "indie pop", "pop"). */
    fun tags(raw: String): Set<String> = raw.lowercase().split(';', ',', '/', '|', '&').map { it.replace('-', ' ').replace('_', ' ').trim().replace(Regex("\\s+"), " ") }
        .filter { it.isNotEmpty() && it != "unknown" && it != "other" }.toSet()

    /** A year from "2014", "2014-05-02" or "", null when there is none. */
    fun year(raw: String): Int? = Regex("(19|20)\\d\\d").find(raw)?.value?.toInt()

    private val generic = setOf("music", "and", "the", "of")
    /** Words too broad to say much: "pop" in "Indie Pop" and in "Pop" alone. */
    private val broad = setOf("pop", "rock", "music", "alternative", "dance", "electronic", "folk")

    /** Two genre tags: the same 1; a word in common that says something ("indie" in "Indie Pop" and "Indie Rock") 0.5; only a broad word ("pop") 0.25. */
    fun tagAlike(a: String, b: String): Double {
        if (a == b) return 1.0
        val shared = a.split(' ').intersect(b.split(' ').toSet()).filter { it.length > 2 && it !in generic }
        return when {
            shared.isEmpty() -> 0.0
            shared.any { it !in broad } -> 0.5
            else -> 0.25
        }
    }

    /** What the rules know about the library: per artist its tags, years and songs, and the playlists' company. */
    class Library(val songs: List<Song>, playlists: List<List<String>> = emptyList(), private val similar: Map<String, List<String>> = emptyMap()) {
        val byArtist: Map<String, List<Song>> = songs.groupBy { norm(it.artist) }
        private val names: Map<String, String> = songs.associate { norm(it.artist) to it.artist }
        private val tagWeights: Map<String, Map<String, Double>> = byArtist.mapValues { (_, list) ->
            val counts = HashMap<String, Double>()
            list.distinctBy { it.album }.forEach { s -> s.genres.forEach { counts[it] = (counts[it] ?: 0.0) + 1.0 } }
            val total = counts.values.sum().takeIf { it > 0 } ?: 1.0
            counts.mapValues { it.value / total }
        }
        private val years: Map<String, Int?> = byArtist.mapValues { (_, list) -> list.mapNotNull { it.year }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] } }
        /** In how many playlists each artist is, and each pair together. */
        private val inLists = HashMap<String, Int>()
        private val together = HashMap<Pair<String, String>, Int>()
        private val similarNorm: Map<String, List<String>> = similar.entries.associate { (k, v) -> norm(k) to v.map(::norm) }

        init {
            val artistOf = songs.associate { it.key to norm(it.artist) }
            for (list in playlists) {
                val artists = list.mapNotNull { artistOf[it] }.distinct()
                artists.forEach { inLists[it] = (inLists[it] ?: 0) + 1 }
                for (i in artists.indices) for (j in i + 1 until artists.size) {
                    val key = pair(artists[i], artists[j])
                    together[key] = (together[key] ?: 0) + 1
                }
            }
        }

        fun name(artist: String) = names[norm(artist)] ?: artist

        /** How alike two artists are, 0 to 1. */
        fun alike(a: String, b: String): Double {
            val x = norm(a)
            val y = norm(b)
            if (x == y) return 1.0
            val ta = tagWeights[x].orEmpty()
            val tb = tagWeights[y].orEmpty()
            // Each tag against its best match on the other side (weighted by how many albums carry it), both ways.
            fun side(from: Map<String, Double>, to: Map<String, Double>) = from.entries.sumOf { (t, w) -> w * (to.keys.maxOfOrNull { tagAlike(t, it) } ?: 0.0) }
            val genre = if (ta.isEmpty() || tb.isEmpty()) 0.0 else 0.5 * (side(ta, tb) + side(tb, ta))
            val ya = years[x]
            val yb = years[y]
            val era = if (ya == null || yb == null) 0.5 else max(0.0, 1.0 - abs(ya - yb) / 20.0)
            val both = together[pair(x, y)] ?: 0
            val company = if (both == 0) 0.0 else both.toDouble() / max(1, min(inLists[x] ?: 0, inLists[y] ?: 0))
            var score = 0.6 * genre + 0.15 * era * (if (genre > 0) 1.0 else 0.3) + 0.25 * min(1.0, company)
            // The server's similar artists (Last.fm through Navidrome) count most, the first ones more.
            val rank = similarNorm[x]?.indexOf(y)?.takeIf { it >= 0 } ?: similarNorm[y]?.indexOf(x)?.takeIf { it >= 0 }
            if (rank != null) score = max(score, 0.6 + 0.4 * (1.0 - rank / 30.0).coerceIn(0.0, 1.0))
            return score.coerceIn(0.0, 1.0)
        }

        /** The artists most alike [artist], with how alike, best first; only those alike enough ([least]). */
        fun near(artist: String, least: Double = 0.3, most: Int = 12): List<Pair<String, Double>> =
            byArtist.keys.filter { it != norm(artist) }.map { it to alike(artist, it) }.filter { it.second >= least }.sortedByDescending { it.second }.take(most)
    }

    fun norm(artist: String) = artist.lowercase().trim()
    private fun pair(a: String, b: String) = if (a < b) a to b else b to a

    /** How much a song is wanted on a list: played and liked songs a little more. */
    private fun appeal(s: Song) = 1.0 + 0.15 * ln(1.0 + s.plays) + if (s.liked) 0.3 else 0.0

    /**
     * Song radio: the seed song first, then songs of the seed artist and of the artists most alike, the more alike the
     * more often, never artists that aren't alike. [size] songs at most, the same each time for the same [seed].
     */
    fun radio(lib: Library, seedArtist: String, seedSong: String?, size: Int = 50, seed: Long = 1L): List<String> {
        var alike = lib.near(seedArtist, least = 0.3)
        if (alike.size < 3) alike = lib.near(seedArtist, least = 0.2)
        val weights = HashMap<String, Double>()
        weights[norm(seedArtist)] = 1.0
        alike.forEach { (a, w) -> weights[a] = w }
        val pool = weights.keys.flatMap { lib.byArtist[it].orEmpty() }.filter { it.key != seedSong }
        val first = lib.songs.firstOrNull { it.key == seedSong }
        val picked = pick(pool, size - (if (first != null) 1 else 0), seed) { weights[norm(it.artist)] ?: 0.0 }
        val spread = spread(picked, avoidFirst = first)
        return listOfNotNull(first?.key) + spread.map { it.key }
    }

    /**
     * A mix of a group of artists: [size] songs, the ones you like and play a little more often, spread so no artist comes
     * twice within three songs. The same each day for the same [seed].
     */
    fun mix(lib: Library, artists: List<String>, size: Int = 50, seed: Long = 1L): List<String> {
        val group = artists.map(::norm).toSet()
        val pool = group.flatMap { lib.byArtist[it].orEmpty() }
        return spread(pick(pool, size, seed) { 1.0 }).map { it.key }
    }

    /**
     * Groups of alike artists for the Daily Mixes, most played artists first: each group starts from an artist and takes
     * those alike it (at least [least]), a group at most [most] artists, every artist in one group.
     */
    fun groups(lib: Library, artistsByPlays: List<String>, count: Int = 4, least: Double = 0.35, most: Int = 8): List<List<String>> {
        val left = artistsByPlays.map(::norm).filter { lib.byArtist.containsKey(it) }.toMutableList()
        val out = mutableListOf<List<String>>()
        while (left.isNotEmpty() && out.size < count) {
            val head = left.removeAt(0)
            val members = left.map { it to lib.alike(head, it) }.filter { it.second >= least }.sortedByDescending { it.second }.take(most - 1).map { it.first }
            left.removeAll(members.toSet())
            if (members.isNotEmpty()) out += listOf(head) + members
        }
        return out.map { g -> g.map(lib::name) }
    }

    /** Draws [count] songs without repeats, each by its weight times its appeal, an artist at most a quarter of the list. */
    private fun pick(pool: List<Song>, count: Int, seed: Long, weight: (Song) -> Double): List<Song> {
        val random = java.util.Random(seed)
        val left = pool.distinctBy { it.key }.toMutableList()
        val cap = max(3, (count * 0.25).toInt())
        val perArtist = HashMap<String, Int>()
        val out = mutableListOf<Song>()
        while (out.size < count && left.isNotEmpty()) {
            val open = left.filter { (perArtist[norm(it.artist)] ?: 0) < cap }.ifEmpty { left }
            val total = open.sumOf { weight(it) * appeal(it) }
            if (total <= 0.0) break
            var r = random.nextDouble() * total
            val choice = open.firstOrNull { r -= weight(it) * appeal(it); r <= 0 } ?: open.last()
            left.remove(choice)
            out += choice
            perArtist[norm(choice.artist)] = (perArtist[norm(choice.artist)] ?: 0) + 1
        }
        return out
    }

    /**
     * The songs in an order where the same artist never comes within [gap] songs and the same album not within [albumGap],
     * as far as the songs allow (with too few artists the gap is kept as wide as it can be). Otherwise the order stays.
     */
    fun spread(songs: List<Song>, gap: Int = 3, albumGap: Int = 5, avoidFirst: Song? = null): List<Song> {
        val left = songs.toMutableList()
        val out = mutableListOf<Song>()
        val recent = ArrayDeque<Song>()
        avoidFirst?.let { recent.addLast(it) }
        while (left.isNotEmpty()) {
            fun ok(s: Song, artistGap: Int, aGap: Int): Boolean {
                val last = recent.toList()
                val byArtist = last.takeLast(artistGap).none { norm(it.artist) == norm(s.artist) }
                val byAlbum = last.takeLast(aGap).none { it.album == s.album && norm(it.artist) == norm(s.artist) }
                return byArtist && byAlbum
            }
            // Of the songs that keep the gap, one by the artist with the most songs still to come (so the end doesn't bunch
            // up), the earliest of those (so the order otherwise stays).
            val remaining = left.groupingBy { norm(it.artist) }.eachCount()
            // The artist gap matters most: the album gap gives way first, then the artist gap step by step.
            val tries = listOf(gap to albumGap) + (gap downTo 0).map { it to 0 }
            var choice: Song? = null
            for ((g, a) in tries) {
                val open = left.filter { ok(it, g, a) }
                if (open.isEmpty()) continue
                val most = open.maxOf { remaining[norm(it.artist)] ?: 0 }
                choice = open.first { (remaining[norm(it.artist)] ?: 0) == most }
                break
            }
            val next = choice ?: left.first()
            left.remove(next)
            out += next
            recent.addLast(next)
            while (recent.size > max(gap, albumGap)) recent.removeFirst()
        }
        return out
    }
}
