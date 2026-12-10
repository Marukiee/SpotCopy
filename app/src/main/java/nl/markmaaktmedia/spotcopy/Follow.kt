package nl.markmaaktmedia.spotcopy

/**
 * Keep playing this, on a Sonos group ([Sonos]) or on another phone that plays its own music ([Remote], Mark
 * 2026-12-10): what plays there and its queue, the same for every screen. Your own song and queue wait here, paused.
 */
object Follow {
    val on: Boolean get() = Sonos.following || Remote.following || Jam.guest
    private val phone: Boolean get() = Remote.following
    /** In someone's Jam: what the host plays and its queue, here too. */
    private val jam: Boolean get() = Jam.guest

    val item: Item? get() = if (jam) Jam.item else if (phone) Remote.followItem else Sonos.followItem
    /** Where the music comes from, after "Playing from": the Sonos queue, Spotify, the radio, or the phone's name. */
    val source: String get() = if (jam) Jam.title(Jam.host.orEmpty()) else if (phone) Remote.active?.name.orEmpty() else Sonos.followSource.label
    val queue: List<Item> get() = if (jam) Jam.items else if (phone) Remote.followQueue else Sonos.followQueue
    /** Where it plays in [queue], from 0; -1 when not known. */
    val at: Int get() = if (jam) Jam.index else if (phone) Remote.followAt else Sonos.followAt
    /** The songs that come next, as positions in [queue]. */
    val next: List<Int> get() = if (jam) (Jam.index + 1 until Jam.queue.size).toList() else if (phone) Remote.followNext else Sonos.followNext
    val playsOn: String? get() = if (phone || jam) null else Sonos.playsOn
    val shuffle: Boolean get() = if (phone || jam) false else Sonos.followShuffle
    val repeat: Int get() = if (phone || jam) 0 else Sonos.followRepeat
    /** Whether the queue there can be put in another order from here (not a Jam's: songs are only added there). */
    val canMove: Boolean get() = !jam
    /** Who added the song at [i] of [queue], in a Jam. */
    fun by(i: Int): String? = if (jam) Jam.by.getOrNull(i)?.who else null

    fun jump(i: Int) = if (jam) Unit else if (phone) Remote.followJump(i) else Sonos.followJump(i)
    fun move(from: Int, to: Int) = if (jam) Unit else if (phone) Remote.followMove(from, to) else Sonos.followMove(from, to)
    fun remove(i: Int) = if (jam) Jam.remove(i) else if (phone) Remote.followRemove(i) else Sonos.followRemove(i)
    fun playNext(i: Int) = if (jam) Unit else if (phone) Remote.followPlayNext(i) else Sonos.followPlayNext(i)
    fun clear() = if (jam) Unit else if (phone) Remote.followClear() else Sonos.followClear()
    /** Next, or the one before (back to the start when it has played a few seconds). */
    fun skip(forward: Boolean, always: Boolean = false) = if (jam) Jam.skip(forward) else if (phone) Remote.followSkip(forward) else Sonos.skip(forward, always)
    // PixelPlayer has no shuffle or repeat to set from here: it shuffles by putting its queue in another order.
    fun toggleShuffle() = if (phone || jam) Toast.show("Shuffle and repeat for $source are set there") else Sonos.followToggleShuffle()
    fun cycleRepeat() = if (phone || jam) Toast.show("Shuffle and repeat for $source are set there") else Sonos.followCycleRepeat()

    /** A song of your own while something else was taken over: it plays there, as Play my music here would. */
    fun mine() { Sonos.mine(); Remote.mine() }
}
