package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.mutableStateMapOf

/** Spotify's sort choices inside a list (the Sort button next to "Find in playlist"). */
enum class ListSort(val label: String) { Custom("Custom order"), Title("Title"), Artist("Artist"), Album("Album"), Added("Recently added") }

/**
 * How each list is sorted, kept per list as Spotify does. Only how the page shows the songs: the order of a playlist on
 * the phone or on Navidrome is never changed by this.
 */
object ListSorts {
    private val chosen = mutableStateMapOf<String, ListSort>()

    /** Liked Songs has no custom order: it starts at Recently added, the rest at their own order. */
    private fun liked(ref: Ref) = ref == Ref.Liked || ref is Ref.LikedBy

    fun choices(ref: Ref): List<ListSort> =
        if (liked(ref)) listOf(ListSort.Title, ListSort.Artist, ListSort.Album, ListSort.Added) else ListSort.entries

    fun of(ref: Ref): ListSort = chosen[ref.code()] ?: run {
        val saved = Store.text("listsort:" + ref.code())
        ListSort.entries.firstOrNull { it.name == saved && it in choices(ref) } ?: if (liked(ref)) ListSort.Added else ListSort.Custom
    }

    fun set(ref: Ref, sort: ListSort) {
        chosen[ref.code()] = sort
        Store.setText("listsort:" + ref.code(), sort.name)
    }
}

/**
 * The songs as the page shows them: only the chosen genre, in the chosen order, and only what matches the words typed
 * in "Find in playlist" (title, artist or album, without minding capitals or accents).
 */
fun arrange(c: Collection, sort: ListSort, query: String, genre: String?): List<Item> {
    var list = c.items
    if (genre != null) list = list.filter { genreOf(it) == genre }
    list = when (sort) {
        ListSort.Custom -> list
        // There is no date per song in a playlist; songs are added at the end, so the newest are last. Liked Songs is newest first already.
        ListSort.Added -> if (c.ref == Ref.Liked || c.ref is Ref.LikedBy) list else list.asReversed()
        ListSort.Title -> list.sortedBy { plainText(it.track.title) }
        ListSort.Artist -> list.sortedWith(compareBy<Item>({ plainText(it.track.artist) }, { plainText(it.album.title) }, { it.track.number }))
        ListSort.Album -> list.sortedWith(compareBy<Item>({ plainText(it.album.title) }, { it.track.number }))
    }
    val q = plainText(query.trim())
    if (q.isNotEmpty()) list = list.filter { plainText(it.track.title).contains(q) || plainText(it.track.artist).contains(q) || plainText(it.album.title).contains(q) }
    return list
}

/** A song's genre as the chips show it: the first one when the tag has several (Navidrome joins them with ";"). */
fun genreOf(item: Item): String = item.album.genre.split(';').firstOrNull()?.trim().orEmpty()

/** The genres in a list, the most common first, at most 15, for Liked Songs' chips. */
fun genresIn(items: List<Item>): List<String> =
    items.map(::genreOf).filter { it.isNotBlank() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(15).map { it.key }

/** Lower case without accents, so "hakan" finds Håkan. */
fun plainText(s: String): String {
    if (s.all { it.code < 128 }) return s.lowercase()
    return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(accents, "")
        .replace("ø", "o").replace("Ø", "o").replace("æ", "ae").replace("Æ", "ae").replace("ß", "ss").lowercase()
}
private val accents = Regex("\\p{Mn}+")
