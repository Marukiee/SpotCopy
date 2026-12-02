package nl.markmaaktmedia.spotcopy

import androidx.compose.ui.graphics.Color

/** One song. [key] is unique over all sources ("local:12", "nd:ab3f") and is what the player knows it by. */
data class Track(
    val key: String,
    val title: String,
    val seconds: Int,
    val artist: String,
    val number: Int,
    /** Where it plays from: a content uri on this phone, or a stream url on the server. */
    val uri: String,
    /** How often the server counted it as played (Navidrome); plays here are counted apart, in [Store.songPlays]. */
    val plays: Int = 0,
    /** Where the file sits on this phone, as "Music/Artist/Album/01 Song.mp3"; empty for a server song. */
    val path: String = "",
    /** When the server last counted it played (seconds since 1970, Navidrome's "played"), 0 when never or unknown. */
    val played: Long = 0,
)

data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val year: String,
    /** What Coil loads for the cover: a content uri, an http url or a drawable. */
    val cover: Any?,
    val tracks: List<Track>,
    /** On this phone, or only on the Navidrome server. */
    val local: Boolean = true,
    val genre: String = "",
    /** When it came into the library, in seconds. */
    val added: Long = 0,
) {
    /** The cover's colour, worked out once the cover has loaded; grey until then. */
    val tint: Long get() = Tints.of(this)
}

/** One song on one album: what a list shows and what plays. */
data class Item(val track: Track, val album: Album) {
    val key get() = track.key
}

/** What a cover spot shows: one cover, four in a grid, the liked songs tile, a round artist, or a mix. */
sealed interface Art {
    data class One(val model: Any?) : Art
    data class Four(val models: List<Any?>) : Art
    data object Liked : Art
    data class Round(val model: Any?) : Art
    data class Mix(val model: Any?, val n: Int, val tint: Long, val label: String? = null) : Art
    /** A playlist with nothing in it yet. */
    data object Blank : Art
    /** Songs with chords: a chord grid on green. */
    data object Chords : Art
}

/** Where a tile or a row leads. */
sealed interface Ref {
    data object Liked : Ref
    data class Mix(val n: Int) : Ref
    data class AlbumOf(val id: String) : Ref
    data class Playlist(val id: String) : Ref
    data class Artist(val name: String) : Ref
    data class Tile(val title: String) : Ref
    /** A radio: endless-feeling play from a song or an artist, made from your own library. */
    data class Radio(val seed: String, val song: Boolean) : Ref
    /** Songs played from search results: Spotify's "Playing from search", the term typed as its name. */
    data class Search(val query: String) : Ref
    /** Your liked songs by one artist (the row on the artist page). */
    data class LikedBy(val artist: String) : Ref
    /** Every song of the library that has chords in the chords folder. */
    data object WithChords : Ref

    /** As text, to keep in the app's storage. */
    fun code(): String = when (this) {
        Liked -> "liked"
        is Mix -> "mix:$n"
        is AlbumOf -> "album:$id"
        is Playlist -> "playlist:$id"
        is Artist -> "artist:$name"
        is Tile -> "tile:$title"
        is Radio -> (if (song) "songradio:" else "radio:") + seed
        is Search -> "search:$query"
        is LikedBy -> "likedby:$artist"
        WithChords -> "chords"
    }

    companion object {
        fun parse(code: String): Ref? {
            val (kind, arg) = code.substringBefore(":") to code.substringAfter(":", "")
            return when (kind) {
                "liked" -> Liked
                "mix" -> arg.toIntOrNull()?.let(::Mix)
                "album" -> AlbumOf(arg)
                "playlist" -> Playlist(arg)
                "artist" -> Artist(arg)
                "tile" -> Tile(arg)
                "radio" -> Radio(arg, false)
                "songradio" -> Radio(arg, true)
                "search" -> Search(arg)
                "likedby" -> LikedBy(arg)
                "chords" -> WithChords
                else -> null
            }
        }
    }
}

data class MixPick(val n: Int, val artists: List<String>)
data class TilePick(val title: String, val color: Long, val artists: List<String>, val albums: List<Album> = emptyList())
data class ShelfPick(
    val ref: Ref, val pinned: Boolean = false, val kind: Kind = Kind.Playlist, val local: Boolean = false,
    val title: String = "", val owner: String = "", val added: Long = 0,
)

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
