package nl.markmaaktmedia.spotcopy

import androidx.compose.ui.graphics.Color

data class Track(val title: String, val seconds: Int, val artist: String)

data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val year: String,
    val cover: Int,
    val tint: Long,
    val tracks: List<Track>,
    /** On this phone, or only on the Navidrome server. */
    val local: Boolean = true,
)

/** One song on one album: what a list shows and what plays. */
data class Item(val track: Track, val album: Album) {
    val key get() = album.id + "/" + track.title
}

/** What a cover spot shows: one cover, four in a grid, the liked songs tile, a round artist, or a mix. */
sealed interface Art {
    data class One(val res: Int) : Art
    data class Four(val res: List<Int>) : Art
    data object Liked : Art
    data class Round(val res: Int) : Art
    data class Mix(val res: Int, val n: Int, val tint: Long) : Art
}

/** Where a tile or a row leads. The data set (sample or personal) names them by artist or by playlist name. */
sealed interface Ref {
    data object Liked : Ref
    data class Mix(val n: Int) : Ref
    data class AlbumBy(val artist: String) : Ref
    data class Playlist(val name: String) : Ref
    data class Artist(val name: String) : Ref
    data class Tile(val title: String) : Ref
}

data class MixPick(val n: Int, val artists: List<String>)
data class PlaylistPick(val name: String, val artists: List<String>)
data class TilePick(val title: String, val color: Long, val artists: List<String>)
data class ShelfPick(val ref: Ref, val pinned: Boolean = false)

enum class Kind { Album, Playlist, Artist }

/** Anything with its own page and a list of songs: an album, a playlist, a mix, Liked Songs or an artist. */
data class Collection(
    val ref: Ref,
    val kind: Kind,
    val title: String,
    /** The line under the title in Your Library, as "Album • artist". */
    val subtitle: String,
    val owner: String,
    val art: Art,
    val tint: Long,
    val items: List<Item>,
    val album: Album? = null,
) {
    val local get() = items.isNotEmpty() && items.all { it.album.local }
    val minutes get() = items.sumOf { it.track.seconds } / 60
}

object Lib {
    val albums = ALBUMS
    val user get() = Picks.user
    fun by(artist: String) = albums.first { it.artist == artist }
    fun cover(artist: String) = by(artist).cover
    fun items(album: Album) = album.tracks.map { Item(it, album) }
    val all get() = albums.flatMap(::items)

    /** Songs from a few artists, taking turns, as a mix or a playlist mixes them. */
    private fun turns(artists: List<String>): List<Item> {
        val lists = artists.map { items(by(it)) }
        return (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }

    fun mixArt(m: MixPick) = Art.Mix(cover(m.artists.first()), m.n, by(m.artists.first()).tint)
    fun mixLine(m: MixPick) = m.artists.joinToString(", ") + " and more"

    /** The start tiles on Search: everything on this phone, everything on Navidrome, and what came in last. */
    val startTiles get() = listOf(
        TilePick("On this phone", 0xFF1E7346, albums.filter { it.local }.map { it.artist }),
        TilePick("Navidrome", 0xFF2D46B9, albums.filter { !it.local }.map { it.artist }),
        TilePick("Recently added", 0xFF477D95, Picks.recentlyAdded),
        TilePick("Liked Songs", 0xFF5038A0, emptyList()),
    ).filter { it.artists.isNotEmpty() || it.title == "Liked Songs" }

    fun open(ref: Ref): Collection = when (ref) {
        Ref.Liked -> {
            val items = Now.likes.toList()
            Collection(ref, Kind.Playlist, "Liked Songs", "Playlist • ${items.size} songs", user, Art.Liked, 0xFF5038E0, items)
        }
        is Ref.Mix -> {
            val m = Picks.mixes.first { it.n == ref.n }
            Collection(ref, Kind.Playlist, "Mix ${m.n}", "Playlist • Made for $user", "SpotCopy", mixArt(m), by(m.artists.first()).tint, turns(m.artists))
        }
        is Ref.AlbumBy -> {
            val a = by(ref.artist)
            Collection(ref, Kind.Album, a.title, "Album • ${a.artist}", a.artist, Art.One(a.cover), a.tint, items(a), album = a)
        }
        is Ref.Playlist -> {
            val p = Picks.playlists.first { it.name == ref.name }
            Collection(ref, Kind.Playlist, p.name, "Playlist • $user", user, Art.Four(p.artists.take(4).map(::cover)), by(p.artists.first()).tint, turns(p.artists))
        }
        is Ref.Artist -> {
            val list = albums.filter { it.artist == ref.name }
            Collection(ref, Kind.Artist, ref.name, "Artist", ref.name, Art.Round(list.first().cover), list.first().tint, list.flatMap(::items))
        }
        is Ref.Tile -> {
            val t = (startTiles + Picks.genres).first { it.title == ref.title }
            if (t.title == "Liked Songs") open(Ref.Liked)
            else Collection(
                ref, Kind.Playlist, t.title, "Playlist • SpotCopy", "SpotCopy",
                Art.Four(t.artists.distinct().take(4).map(::cover).let { if (it.size < 4) List(4) { i -> it[i % it.size] } else it }),
                t.color, turns(t.artists.distinct()),
            )
        }
    }
}

fun Track.artistLine(): String = artist.replace(";", ", ")

fun duration(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

/** A cover's colour, made deep enough for white text on it, as the headers and the player use it. */
fun tintColor(tint: Long, value: Float = 0.42f, minSat: Float = 0.35f): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV((tint and 0xFFFFFFFF).toInt(), hsv)
    if (hsv[1] < 0.12f) { hsv[0] = 220f; hsv[1] = 0.12f }
    hsv[1] = hsv[1].coerceIn(minSat, 0.8f)
    hsv[2] = value
    return Color(android.graphics.Color.HSVToColor(hsv))
}
