package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What plays, where and how. No sound yet: the screens move as if it plays, so the design can be tried. */
object Now {
    var from by mutableStateOf<Ref>(Ref.AlbumBy(Picks.playing.first))
    var queue by mutableStateOf(Lib.items(Lib.by(Picks.playing.first)))
    var index by mutableIntStateOf(queue.indexOfFirst { it.track.title == Picks.playing.second }.coerceAtLeast(0))
    val item get() = queue[index]
    var playing by mutableStateOf(true)
    /** How far into the song, as a share of it. */
    var position by mutableFloatStateOf(0.35f)
    var shuffle by mutableStateOf(true)
    var loop by mutableStateOf(false)
    var device by mutableStateOf(SPEAKERS.first())

    /** Liked songs, newest first. */
    val likes = mutableStateListOf<Item>().apply {
        addAll(Picks.liked.flatMap { Lib.items(Lib.by(it)).take(2) })
        if (none { it.key == item.key }) add(0, item)
    }

    fun liked(i: Item) = likes.any { it.key == i.key }
    fun toggleLike(i: Item) {
        if (liked(i)) likes.removeAll { it.key == i.key } else likes.add(0, i)
    }

    fun play(c: Collection, at: Int) {
        if (c.items.isEmpty()) return
        from = c.ref; queue = c.items; index = at; position = 0f; playing = true
    }

    fun next() {
        index = (index + 1) % queue.size; position = 0f
    }

    fun previous() {
        if (position * item.track.seconds > 3) position = 0f else { index = (index - 1 + queue.size) % queue.size; position = 0f }
    }

    val onPhone get() = device == PHONE
}

/** The speakers in the house, as PixelPlayer finds them on Sonos, and this phone itself. */
const val PHONE = "This phone"
val SPEAKERS = listOf("Living Room", "Kitchen", "Bedroom", "Office")
